package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Crafter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.GrindstoneInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.SmithingInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.view.AnvilView;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** G7-M40-01 ground-world guard tests for extracted artifacts, keys, tactical items and tomes. */
final class RaidExtractedItemGuardListenerTest {
    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-00000000b230");

    private Server previousServer;

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    @BeforeEach
    void installServer() {
        previousServer = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
    }

    @AfterEach
    void restoreServer() {
        BukkitServerTestSupport.restore(previousServer);
    }

    // ------------------------------------------------------------------ fixtures

    private static World world(String name) {
        return BukkitServerTestSupport.proxy(World.class, (m, a) -> "getName".equals(m.getName()) ? name : null);
    }

    private static String plain(Object value) {
        if (value instanceof String s) {
            return s;
        }
        if (value instanceof Component c) {
            return PlainTextComponentSerializer.plainText().serialize(c);
        }
        if (value instanceof ComponentLike like) {
            return PlainTextComponentSerializer.plainText().serialize(like.asComponent());
        }
        return String.valueOf(value);
    }

    private static final class PlayerFixture {
        final AtomicReference<World> world;
        final AtomicReference<ItemStack> mainHand = new AtomicReference<>();
        final AtomicReference<ItemStack> offHand = new AtomicReference<>();
        final AtomicBoolean sneaking = new AtomicBoolean(false);
        volatile boolean sneakingThrows;
        volatile boolean hotbarThrows;
        final ItemStack[] hotbar = new ItemStack[9];
        final List<String> notifications = new ArrayList<>();
        final PlayerInventory inventory;
        final Player player;

        PlayerFixture(World initialWorld) {
            this.world = new AtomicReference<>(initialWorld);
            this.inventory =
                    BukkitServerTestSupport.proxy(
                            PlayerInventory.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getItemInMainHand" -> mainHand.get();
                                        case "setItemInMainHand" -> {
                                            mainHand.set((ItemStack) a[0]);
                                            yield null;
                                        }
                                        case "getItemInOffHand" -> offHand.get();
                                        case "setItemInOffHand" -> {
                                            offHand.set((ItemStack) a[0]);
                                            yield null;
                                        }
                                        case "getItem" -> {
                                            if (hotbarThrows) {
                                                throw new RuntimeException("stubbed hotbar failure");
                                            }
                                            int slot = (Integer) a[0];
                                            yield slot >= 0 && slot < hotbar.length ? hotbar[slot] : null;
                                        }
                                        case "setItem" -> {
                                            if (a.length >= 2 && a[0] instanceof Integer slot) {
                                                if (slot >= 0 && slot < hotbar.length) {
                                                    hotbar[slot] = (ItemStack) a[1];
                                                }
                                            }
                                            yield null;
                                        }
                                        default -> null;
                                    });
            this.player =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getUniqueId" -> P1;
                                        case "getName" -> "guardTester";
                                        case "isOnline" -> true;
                                        case "getWorld" -> world.get();
                                        case "isSneaking" -> {
                                            if (sneakingThrows) {
                                                throw new RuntimeException("stubbed sneaking failure");
                                            }
                                            yield sneaking.get();
                                        }
                                        case "getLocation" -> new Location(world.get(), 0, 64, 0);
                                        case "getInventory" -> inventory;
                                        case "sendMessage" -> {
                                            if (a.length > 0 && a[0] != null) {
                                                notifications.add(plain(a[0]));
                                            }
                                            yield null;
                                        }
                                        case "sendActionBar" -> {
                                            if (a.length > 0 && a[0] != null) {
                                                notifications.add(plain(a[0]));
                                            }
                                            yield null;
                                        }
                                        default -> null;
                                    });
        }

        void setWorld(World newWorld) {
            world.set(newWorld);
        }

        void clearNotifications() {
            notifications.clear();
        }
    }

    private static Block block(World world, Material type) {
        return block(world, type, null);
    }

    private static Block block(World world, Material type, BlockState state) {
        return BukkitServerTestSupport.proxy(
                Block.class,
                (m, a) ->
                        switch (m.getName()) {
                            case "getWorld" -> world;
                            case "getType" -> type;
                            case "getLocation" -> new Location(world, 0, 64, 0);
                            case "getState" -> state;
                            case "getX" -> 0;
                            case "getY" -> 64;
                            case "getZ" -> 0;
                            default -> null;
                        });
    }

    private static BlockState blockState(World world, Material type) {
        return BukkitServerTestSupport.proxy(
                BlockState.class,
                (m, a) ->
                        switch (m.getName()) {
                            case "getWorld" -> world;
                            case "getType" -> type;
                            case "getLocation" -> new Location(world, 0, 64, 0);
                            default -> null;
                        });
    }

    private static Inventory inventory(
            InventoryType type, int size, Location location, Object holder, ItemStack[] contents) {
        ItemStack[] backing = contents != null ? contents : new ItemStack[size];
        return BukkitServerTestSupport.proxy(
                Inventory.class,
                (m, a) ->
                        switch (m.getName()) {
                            case "getType" -> type;
                            case "getSize" -> backing.length;
                            case "getItem" -> {
                                int slot = (Integer) a[0];
                                yield slot >= 0 && slot < backing.length ? backing[slot] : null;
                            }
                            case "setItem" -> {
                                int slot = (Integer) a[0];
                                if (slot >= 0 && slot < backing.length) {
                                    backing[slot] = (ItemStack) a[1];
                                }
                                yield null;
                            }
                            case "getContents" -> backing.clone();
                            case "getStorageContents" -> backing.clone();
                            case "getLocation" -> location;
                            case "getHolder" -> holder;
                            default -> null;
                        });
    }

    private static InventoryView view(
            Player player,
            Inventory top,
            Inventory bottom,
            AtomicReference<ItemStack> cursor,
            Map<Integer, ItemStack> rawItems) {
        Map<Integer, ItemStack> items = rawItems != null ? rawItems : new HashMap<>();
        return BukkitServerTestSupport.proxy(
                InventoryView.class,
                (m, a) ->
                        switch (m.getName()) {
                            case "getPlayer" -> player;
                            case "getTopInventory" -> top;
                            case "getBottomInventory" -> bottom;
                            case "getInventory" -> {
                                int raw = (Integer) a[0];
                                yield raw >= 0 && raw < top.getSize() ? top : bottom;
                            }
                            case "getItem" -> {
                                int raw = (Integer) a[0];
                                if (items.containsKey(raw)) {
                                    yield items.get(raw);
                                }
                                Inventory inv = raw >= 0 && raw < top.getSize() ? top : bottom;
                                int slot = raw >= top.getSize() ? raw - top.getSize() : raw;
                                yield inv == null ? null : inv.getItem(slot);
                            }
                            case "setItem" -> {
                                items.put((Integer) a[0], (ItemStack) a[1]);
                                yield null;
                            }
                            case "getCursor" -> cursor == null ? null : cursor.get();
                            case "setCursor" -> {
                                if (cursor != null) {
                                    cursor.set((ItemStack) a[0]);
                                }
                                yield null;
                            }
                            case "convertSlot" -> {
                                int raw = (Integer) a[0];
                                yield raw >= top.getSize() ? raw - top.getSize() : raw;
                            }
                            case "getSlotType" -> InventoryType.SlotType.CONTAINER;
                            case "getType" -> top.getType();
                            default -> null;
                        });
    }

    private static ItemStack extractedArtifact(RaidArtifactCatalog.ArtifactSpec spec) {
        ItemStack stack =
                RaidArtifactItems.createArtifact(
                        new RaidArtifactCatalog.RolledArtifact(
                                spec, spec.minCoins(), spec.minCoins() * 100L),
                        "run-extracted");
        RaidLootTag.clearToVanilla(stack);
        return stack;
    }

    private static ItemStack extracted(ItemStack stack) {
        RaidLootTag.clearToVanilla(stack);
        return stack;
    }

    private static Item droppedItem(ItemStack stack, World world) {
        return BukkitServerTestSupport.proxy(
                Item.class,
                (m, a) ->
                        switch (m.getName()) {
                            case "getItemStack" -> stack;
                            case "getWorld" -> world;
                            default -> null;
                        });
    }

    private static RaidArtifactCatalog.ArtifactSpec artifactSpecById(String id) {
        return RaidArtifactCatalog.allSpecs().stream()
                .filter(s -> s.id().equals(id))
                .findFirst()
                .orElseThrow();
    }

    private static PlayerInteractEvent rightClickBlock(
            Player player, ItemStack item, World world, Material clickedType) {
        return new PlayerInteractEvent(
                player, Action.RIGHT_CLICK_BLOCK, item, block(world, clickedType), BlockFace.UP,
                EquipmentSlot.HAND);
    }

    private static void assertArtifactPdcPreserved(ItemStack stack, RaidArtifactCatalog.ArtifactSpec spec) {
        assertFalse(RaidLootTag.isRaidLoot(stack), spec.id() + " must be extracted (no raid_loot)");
        assertEquals(spec.id(), RaidArtifactItems.readArtifactId(stack));
        assertEquals(spec.minCoins() * 100L, RaidArtifactItems.readAnyArtifactValueMinor(stack));
        assertEquals(
                spec.minCoins() * 100L,
                RaidArtifactItems.appraiseExtractedUnitMinor(stack),
                spec.id() + " appraisal value must survive guard denial");
    }

    // ------------------------------------------------------------------ identification

    @Test
    void allExtractedKindsAreIdentifiedAfterRaidLootIsStrippedAndPlainItemsAreNot() {
        RaidExtractedItemGuardListener guard = new RaidExtractedItemGuardListener("fugu_raid");
        assertNotNull(guard);
        assertEquals(25, RaidArtifactCatalog.allSpecs().size(), "artifact catalog must stay at 25 kinds");

        for (RaidArtifactCatalog.ArtifactSpec spec : RaidArtifactCatalog.allSpecs()) {
            ItemStack artifact = extractedArtifact(spec);
            assertTrue(
                    RaidExtractedItemGuardListener.isProtectedItem(artifact), spec.id() + " must be protected");
            assertArtifactPdcPreserved(artifact, spec);
        }

        ItemStack key = extracted(RaidGimmickService.createRaidKey("run-1", 2));
        assertTrue(RaidGimmickService.isRaidKey(key));
        assertTrue(RaidExtractedItemGuardListener.isProtectedItem(key));
        assertEquals(
                2,
                key.getItemMeta()
                        .getPersistentDataContainer()
                        .get(RaidGimmickService.RAID_KEY_TIER_KEY, PersistentDataType.INTEGER));

        List<ItemStack> tactical =
                List.of(
                        extracted(RaidTacticalItems.createMedkit("run-1")),
                        extracted(RaidTacticalItems.createExtractFlare("run-1")),
                        extracted(RaidTacticalItems.createSmokeBomb("run-1")),
                        extracted(RaidTacticalItems.createSonarCompass("run-1")),
                        extracted(RaidTacticalItems.createReviveSyringe("run-1")));
        assertEquals(5, tactical.size());
        for (ItemStack item : tactical) {
            assertTrue(RaidTacticalItems.isTacticalItem(item), "tactical kind must survive extraction");
            assertTrue(RaidExtractedItemGuardListener.isProtectedItem(item));
        }
        assertEquals(
                RaidTacticalItems.SONAR_DEFAULT_USES,
                RaidTacticalItems.readUses(tactical.get(3), 0),
                "sonar tactical_uses must survive extraction");

        ItemStack tome = extracted(RaidSealedTomeItems.createSealedTome("run-1", 3, true));
        assertTrue(RaidSealedTomeItems.isSealedTome(tome));
        assertTrue(RaidSealedTomeItems.isFromBoss(tome));
        assertEquals(3, RaidSealedTomeItems.sealedTier(tome));
        assertTrue(RaidExtractedItemGuardListener.isProtectedItem(tome));

        // Plain vanilla items with the same icons must never be flagged.
        for (Material material :
                List.of(
                        Material.BREAD,
                        Material.DIAMOND,
                        Material.ENDER_EYE,
                        Material.TRIPWIRE_HOOK,
                        Material.BLAZE_POWDER,
                        Material.GUNPOWDER,
                        Material.GHAST_TEAR,
                        Material.RECOVERY_COMPASS,
                        Material.GLISTERING_MELON_SLICE,
                        Material.ENCHANTED_BOOK,
                        Material.GOLD_INGOT,
                        Material.NETHER_STAR)) {
            assertFalse(
                    RaidExtractedItemGuardListener.isProtectedItem(new ItemStack(material, 1)),
                    material + " plain item must not be protected");
        }
        assertFalse(RaidExtractedItemGuardListener.isProtectedItem(null));
        assertFalse(
                RaidExtractedItemGuardListener.isProtectedItem(
                        new RaidLootTagVanillaTest.PaperRuntime.FakeItemStack(Material.AIR, 0, null)));

        // Fail-closed fallback: an artifact_id alone (value row damaged) is still protected.
        ItemStack damagedArtifact = new ItemStack(Material.NETHER_STAR, 1);
        ItemMeta meta = damagedArtifact.getItemMeta();
        assertNotNull(meta);
        meta.getPersistentDataContainer()
                .set(RaidArtifactItems.ARTIFACT_ID_KEY, PersistentDataType.STRING, "t4_astral_star");
        damagedArtifact.setItemMeta(meta);
        assertEquals(0L, RaidArtifactItems.readAnyArtifactValueMinor(damagedArtifact));
        assertTrue(RaidExtractedItemGuardListener.isProtectedItem(damagedArtifact));

        assertTrue(RaidExtractedItemGuardListener.shouldGuardWorld("world", "fugu_raid"));
        assertFalse(RaidExtractedItemGuardListener.shouldGuardWorld("fugu_raid", "fugu_raid"));
        assertTrue(RaidExtractedItemGuardListener.shouldGuardWorld(null, "fugu_raid"));
    }

    // ------------------------------------------------------------------ interact / place / consume

    @Test
    void overworldInteractPlaceConsumeAndEntityUseAreDeniedWithPdcPreserved() {
        RaidExtractedItemGuardListener guard = new RaidExtractedItemGuardListener();
        World overworld = world("world");
        PlayerFixture fixture = new PlayerFixture(overworld);

        // Every extracted artifact: right-click air (includes ENDER_EYE throw icons).
        for (RaidArtifactCatalog.ArtifactSpec spec : RaidArtifactCatalog.allSpecs()) {
            ItemStack artifact = extractedArtifact(spec);
            fixture.mainHand.set(artifact);
            fixture.clearNotifications();
            PlayerInteractEvent event =
                    new PlayerInteractEvent(
                            fixture.player, Action.RIGHT_CLICK_AIR, artifact, null, BlockFace.NORTH,
                            EquipmentSlot.HAND);
            guard.onPlayerInteract(event);
            assertTrue(event.isCancelled(), spec.id() + " right-click air must be denied");
            assertEquals(Event.Result.DENY, event.useItemInHand(), spec.id());
            assertEquals(Event.Result.DENY, event.useInteractedBlock(), spec.id());
            assertTrue(
                    fixture.notifications.stream().anyMatch(s -> s.contains("レイドアイテム")),
                    spec.id() + " must notify player: " + fixture.notifications);
            assertArtifactPdcPreserved(artifact, spec);
        }

        // Right-click on brewing stand / furnace blocks with an artifact in hand.
        RaidArtifactCatalog.ArtifactSpec lich =
                RaidArtifactCatalog.allSpecs().stream()
                        .filter(s -> s.id().equals("t2_lich_phylactery"))
                        .findFirst()
                        .orElseThrow();
        ItemStack lichArtifact = extractedArtifact(lich);
        for (Material prop : List.of(Material.BREWING_STAND, Material.FURNACE, Material.CRAFTING_TABLE)) {
            PlayerInteractEvent event =
                    new PlayerInteractEvent(
                            fixture.player,
                            Action.RIGHT_CLICK_BLOCK,
                            lichArtifact,
                            block(overworld, prop),
                            BlockFace.UP,
                            EquipmentSlot.HAND);
            guard.onPlayerInteract(event);
            assertTrue(event.isCancelled(), prop + " use must be denied");
            assertEquals(Event.Result.DENY, event.useItemInHand(), prop.toString());
        }

        // Raid key and tactical items on the ground. (A plain chest is safe storage and is now
        // allowed with a protected hand; see protectedHandStillOpensSafeStorageAndNormalBlocks.)
        ItemStack key = extracted(RaidGimmickService.createRaidKey("run-1", 1));
        PlayerInteractEvent keyEvent =
                new PlayerInteractEvent(
                        fixture.player, Action.RIGHT_CLICK_BLOCK, key, block(overworld, Material.BREWING_STAND),
                        BlockFace.UP, EquipmentSlot.HAND);
        guard.onPlayerInteract(keyEvent);
        assertTrue(keyEvent.isCancelled(), "raid key ground use must be denied");
        assertTrue(RaidExtractedItemGuardListener.isProtectedItem(key));

        ItemStack medkit = extracted(RaidTacticalItems.createMedkit("run-1"));
        fixture.mainHand.set(medkit);
        PlayerInteractEvent medkitEvent =
                new PlayerInteractEvent(
                        fixture.player, Action.RIGHT_CLICK_AIR, medkit, null, BlockFace.NORTH,
                        EquipmentSlot.HAND);
        guard.onPlayerInteract(medkitEvent);
        assertTrue(medkitEvent.isCancelled(), "tactical ground use must be denied");
        assertEquals(RaidTacticalItems.KIND_MEDKIT, RaidTacticalItems.tacticalKind(medkit));

        // Left-click (attack / break attempt) is not a consumption path and stays untouched.
        // PlayerInteractEvent starts cancelled for air clicks in Bukkit, so compare against
        // the event's initial state instead of isCancelled().
        PlayerInteractEvent leftClick =
                new PlayerInteractEvent(
                        fixture.player, Action.LEFT_CLICK_AIR, lichArtifact, null, BlockFace.NORTH,
                        EquipmentSlot.HAND);
        Event.Result leftClickInitial = leftClick.useItemInHand();
        fixture.clearNotifications();
        guard.onPlayerInteract(leftClick);
        assertEquals(leftClickInitial, leftClick.useItemInHand(), "left-click must not be changed by the guard");
        assertTrue(fixture.notifications.isEmpty(), "left-click must not trigger a denial notice");

        // Normal items keep vanilla behaviour.
        ItemStack bread = new ItemStack(Material.BREAD, 1);
        PlayerInteractEvent breadEvent =
                new PlayerInteractEvent(
                        fixture.player, Action.RIGHT_CLICK_AIR, bread, null, BlockFace.NORTH,
                        EquipmentSlot.HAND);
        guard.onPlayerInteract(breadEvent);
        assertTrue(
                breadEvent.useItemInHand() != Event.Result.DENY,
                "normal bread right-click must be allowed");

        // Block placement: RAW_GOLD_BLOCK artifact (t3_vault_crown) must never be set as a block.
        RaidArtifactCatalog.ArtifactSpec crown =
                RaidArtifactCatalog.allSpecs().stream()
                        .filter(s -> s.id().equals("t3_vault_crown"))
                        .findFirst()
                        .orElseThrow();
        ItemStack crownArtifact = extractedArtifact(crown);
        BlockPlaceEvent place =
                new BlockPlaceEvent(
                        block(overworld, Material.RAW_GOLD_BLOCK),
                        blockState(overworld, Material.AIR),
                        block(overworld, Material.STONE),
                        crownArtifact,
                        fixture.player,
                        true,
                        EquipmentSlot.HAND);
        guard.onBlockPlace(place);
        assertTrue(place.isCancelled(), "extracted artifact block placement must be denied");
        assertArtifactPdcPreserved(crownArtifact, crown);

        BlockPlaceEvent normalPlace =
                new BlockPlaceEvent(
                        block(overworld, Material.DIRT),
                        blockState(overworld, Material.AIR),
                        block(overworld, Material.STONE),
                        new ItemStack(Material.DIRT, 1),
                        fixture.player,
                        true,
                        EquipmentSlot.HAND);
        guard.onBlockPlace(normalPlace);
        assertFalse(normalPlace.isCancelled(), "normal block placement must be allowed");

        // Consumption: medkit-style tactical item eaten on the ground is denied; bread is fine.
        PlayerItemConsumeEvent consume =
                new PlayerItemConsumeEvent(fixture.player, medkit, EquipmentSlot.HAND);
        guard.onPlayerItemConsume(consume);
        assertTrue(consume.isCancelled(), "protected consume must be denied");
        assertTrue(RaidTacticalItems.isTacticalItem(medkit), "medkit identity must survive denied consume");

        PlayerItemConsumeEvent breadConsume =
                new PlayerItemConsumeEvent(
                        fixture.player, new ItemStack(Material.BREAD, 1), EquipmentSlot.HAND);
        guard.onPlayerItemConsume(breadConsume);
        assertFalse(breadConsume.isCancelled(), "normal consume must be allowed");

        // Item frame (entity) use with an artifact in the main hand.
        fixture.mainHand.set(lichArtifact);
        ItemFrame frame =
                BukkitServerTestSupport.proxy(
                        ItemFrame.class,
                        (m, a) -> "getWorld".equals(m.getName()) ? overworld : null);
        PlayerInteractEntityEvent frameEvent =
                new PlayerInteractEntityEvent(fixture.player, frame, EquipmentSlot.HAND);
        guard.onPlayerInteractEntity(frameEvent);
        assertTrue(frameEvent.isCancelled(), "putting an artifact into an item frame must be denied");

        // Villager/NPC interact must stay open so trader GUIs remain reachable with any hand.
        Villager villager =
                BukkitServerTestSupport.proxy(
                        Villager.class, (m, a) -> "getWorld".equals(m.getName()) ? overworld : null);
        PlayerInteractEntityEvent villagerEvent =
                new PlayerInteractEntityEvent(fixture.player, villager, EquipmentSlot.HAND);
        guard.onPlayerInteractEntity(villagerEvent);
        assertFalse(villagerEvent.isCancelled(), "villager interact must not be blocked by the guard");

        // Armor stand manipulation with a protected player item.
        ArmorStand stand =
                BukkitServerTestSupport.proxy(
                        ArmorStand.class, (m, a) -> "getWorld".equals(m.getName()) ? overworld : null);
        PlayerArmorStandManipulateEvent standEvent =
                new PlayerArmorStandManipulateEvent(
                        fixture.player, stand, lichArtifact, null, EquipmentSlot.HAND, EquipmentSlot.HAND);
        guard.onPlayerArmorStandManipulate(standEvent);
        assertTrue(standEvent.isCancelled(), "equipping an artifact onto an armor stand must be denied");
        assertArtifactPdcPreserved(lichArtifact, lich);
    }

    @Test
    void sealedTomeRightClickIsLeftAloneAndTomeListenerStillOpensIt() {
        RaidExtractedItemGuardListener guard = new RaidExtractedItemGuardListener();
        World overworld = world("world");
        PlayerFixture fixture = new PlayerFixture(overworld);

        ItemStack tome = extracted(RaidSealedTomeItems.createSealedTome("run-1", 2, false));
        fixture.mainHand.set(tome);
        for (Action action : List.of(Action.RIGHT_CLICK_AIR, Action.RIGHT_CLICK_BLOCK)) {
            Block clicked = action == Action.RIGHT_CLICK_BLOCK ? block(overworld, Material.STONE) : null;
            PlayerInteractEvent event =
                    new PlayerInteractEvent(
                            fixture.player, action, tome, clicked, BlockFace.UP, EquipmentSlot.HAND);
            guard.onPlayerInteract(event);
            assertTrue(
                    event.useItemInHand() != Event.Result.DENY,
                    "sealed tome " + action + " must be left for RaidTomeListener");
            if (action == Action.RIGHT_CLICK_BLOCK) {
                assertFalse(event.isCancelled(), "sealed tome block opening must stay untouched");
                assertTrue(
                        event.useInteractedBlock() != Event.Result.DENY,
                        "sealed tome block interaction must stay untouched");
            }
        }
        assertTrue(RaidSealedTomeItems.isSealedTome(tome), "guard must not consume or mutate the tome");

        // End-to-end on the same event object: guard first (no denial), then the real tome listener.
        JavaPlugin plugin =
                TestPluginSupport.plugin(new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService =
                new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        try {
            AtomicBoolean combatOk = new AtomicBoolean(true);
            RaidCombatSoftDep combatDep =
                    new RaidCombatSoftDep(
                            RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                            new RaidCombatSoftDep.CombatGateway() {
                                @Override
                                public RaidCombatSoftDep.TomeOpenOutcome openSealedTome(
                                        Player p, int raidTier, boolean fromBoss, String idempotencyKey) {
                                    if (!combatOk.get()) {
                                        return RaidCombatSoftDep.TomeOpenOutcome.failClosed("full");
                                    }
                                    return new RaidCombatSoftDep.TomeOpenOutcome(
                                            true, "blaze_slash", "ブレイズスラッシュ", "伝説", 3, true,
                                            "hotbar", "ok");
                                }

                                @Override
                                public boolean grantExtractionBonus(UUID playerId, long combatXp, int bonusProofs) {
                                    return true;
                                }
                            });
            RaidTomeListener tomeListener = new RaidTomeListener(worldService, combatDep);
            PlayerInteractEvent event =
                    new PlayerInteractEvent(
                            fixture.player, Action.RIGHT_CLICK_AIR, tome, null, BlockFace.NORTH,
                            EquipmentSlot.HAND);
            guard.onPlayerInteract(event);
            assertTrue(
                    event.useItemInHand() != Event.Result.DENY,
                    "guard must not deny the tome opening event");
            tomeListener.onPlayerInteract(event);
            assertNull(fixture.mainHand.get(), "successful tome opening must consume exactly the tome");
            assertTrue(
                    fixture.notifications.stream().anyMatch(s -> s.contains("ブレイズスラッシュ")),
                    "tome opening result must still be reported: " + fixture.notifications);
        } finally {
            worldService.shutdown();
        }
    }

    // ------------------------------------------------------------------ crafting stations

    private static CraftingInventory craftingInventory(ItemStack[] matrix, AtomicReference<ItemStack> result) {
        return BukkitServerTestSupport.proxy(
                CraftingInventory.class,
                (m, a) ->
                        switch (m.getName()) {
                            case "getMatrix" -> matrix.clone();
                            case "getResult" -> result.get();
                            case "setResult" -> {
                                result.set((ItemStack) a[0]);
                                yield null;
                            }
                            case "getType" -> InventoryType.WORKBENCH;
                            case "getSize" -> 10;
                            case "getItem" -> {
                                int slot = (Integer) a[0];
                                if (slot == 0) {
                                    yield result.get();
                                }
                                int idx = slot - 1;
                                yield idx >= 0 && idx < matrix.length ? matrix[idx] : null;
                            }
                            case "getContents" -> {
                                ItemStack[] all = new ItemStack[matrix.length + 1];
                                all[0] = result.get();
                                System.arraycopy(matrix, 0, all, 1, matrix.length);
                                yield all;
                            }
                            default -> null;
                        });
    }

    private static InventoryView simpleView(Player player, Inventory top) {
        AtomicReference<ItemStack> cursor = new AtomicReference<>();
        Inventory bottom = inventory(InventoryType.PLAYER, 36, null, player, new ItemStack[36]);
        return view(player, top, bottom, cursor, new HashMap<>());
    }

    @Test
    void craftPrepareAnvilGrindstoneSmithingAndCrafterAreSuppressedForProtectedInputs() {
        RaidExtractedItemGuardListener guard = new RaidExtractedItemGuardListener();
        World overworld = world("world");
        PlayerFixture fixture = new PlayerFixture(overworld);
        RaidArtifactCatalog.ArtifactSpec spec = RaidArtifactCatalog.allSpecs().get(0);
        ItemStack artifact = extractedArtifact(spec);

        // PrepareItemCraft: protected in matrix -> result cleared, PDC preserved.
        ItemStack[] matrix = new ItemStack[9];
        matrix[0] = artifact;
        AtomicReference<ItemStack> preparedResult = new AtomicReference<>(new ItemStack(Material.BREAD));
        CraftingInventory craftingInv = craftingInventory(matrix, preparedResult);
        PrepareItemCraftEvent prepareCraft =
                new PrepareItemCraftEvent(craftingInv, simpleView(fixture.player, craftingInv), false);
        guard.onPrepareItemCraft(prepareCraft);
        assertNull(preparedResult.get(), "prepare-craft must clear the result for a protected matrix");
        assertArtifactPdcPreserved(artifact, spec);

        // PrepareItemCraft with only normal items keeps its result.
        ItemStack[] normalMatrix = new ItemStack[9];
        normalMatrix[0] = new ItemStack(Material.WHEAT);
        AtomicReference<ItemStack> normalResult = new AtomicReference<>(new ItemStack(Material.BREAD));
        CraftingInventory normalCraftingInv = craftingInventory(normalMatrix, normalResult);
        guard.onPrepareItemCraft(
                new PrepareItemCraftEvent(
                        normalCraftingInv, simpleView(fixture.player, normalCraftingInv), false));
        assertNotNull(normalResult.get(), "normal prepare-craft result must survive");
        assertEquals(Material.BREAD, normalResult.get().getType());

        // CraftItem click: protected matrix -> cancelled.
        Recipe recipe = BukkitServerTestSupport.proxy(Recipe.class, (m, a) -> null);
        AtomicReference<ItemStack> craftResult = new AtomicReference<>(new ItemStack(Material.BREAD));
        CraftingInventory craftInv = craftingInventory(matrix, craftResult);
        CraftItemEvent craftEvent =
                new CraftItemEvent(
                        recipe,
                        simpleView(fixture.player, craftInv),
                        InventoryType.SlotType.RESULT,
                        0,
                        ClickType.LEFT,
                        InventoryAction.PICKUP_ALL);
        guard.onCraftItem(craftEvent);
        assertTrue(craftEvent.isCancelled(), "crafting with a protected ingredient must be cancelled");
        assertArtifactPdcPreserved(artifact, spec);

        AtomicReference<ItemStack> normalCraftResult =
                new AtomicReference<>(new ItemStack(Material.BREAD));
        CraftingInventory normalCraftInv = craftingInventory(normalMatrix, normalCraftResult);
        CraftItemEvent normalCraft =
                new CraftItemEvent(
                        recipe,
                        simpleView(fixture.player, normalCraftInv),
                        InventoryType.SlotType.RESULT,
                        0,
                        ClickType.LEFT,
                        InventoryAction.PICKUP_ALL);
        guard.onCraftItem(normalCraft);
        assertFalse(normalCraft.isCancelled(), "normal crafting must be allowed");

        // PrepareAnvil.
        AnvilInventory anvilInv =
                BukkitServerTestSupport.proxy(
                        AnvilInventory.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getContents" -> new ItemStack[] {artifact, null, null};
                                    case "getType" -> InventoryType.ANVIL;
                                    case "getSize" -> 3;
                                    case "getItem" -> (Integer) a[0] == 0 ? artifact : null;
                                    default -> null;
                                });
        AnvilView anvilView =
                BukkitServerTestSupport.proxy(
                        AnvilView.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getPlayer" -> fixture.player;
                                    case "getTopInventory" -> anvilInv;
                                    case "getType" -> InventoryType.ANVIL;
                                    default -> null;
                                });
        PrepareAnvilEvent anvilEvent = new PrepareAnvilEvent(anvilView, new ItemStack(Material.BREAD));
        guard.onPrepareAnvil(anvilEvent);
        assertNull(anvilEvent.getResult(), "anvil result must be cleared for a protected input");

        // PrepareGrindstone.
        GrindstoneInventory grindInv =
                BukkitServerTestSupport.proxy(
                        GrindstoneInventory.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getContents" -> new ItemStack[] {artifact, null};
                                    case "getType" -> InventoryType.GRINDSTONE;
                                    case "getSize" -> 2;
                                    case "getItem" -> (Integer) a[0] == 0 ? artifact : null;
                                    default -> null;
                                });
        PrepareGrindstoneEvent grindEvent =
                new PrepareGrindstoneEvent(
                        simpleView(fixture.player, grindInv), new ItemStack(Material.BREAD));
        guard.onPrepareGrindstone(grindEvent);
        assertNull(grindEvent.getResult(), "grindstone result must be cleared for a protected input");

        // PrepareSmithing.
        SmithingInventory smithInv =
                BukkitServerTestSupport.proxy(
                        SmithingInventory.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getContents" -> new ItemStack[] {null, artifact, null};
                                    case "getType" -> InventoryType.SMITHING;
                                    case "getSize" -> 4;
                                    case "getItem" -> (Integer) a[0] == 1 ? artifact : null;
                                    default -> null;
                                });
        PrepareSmithingEvent smithEvent =
                new PrepareSmithingEvent(
                        simpleView(fixture.player, smithInv), new ItemStack(Material.BREAD));
        guard.onPrepareSmithing(smithEvent);
        assertNull(smithEvent.getResult(), "smithing result must be cleared for a protected input");
        assertArtifactPdcPreserved(artifact, spec);

        // CrafterCraftEvent (automated crafter block): protected input inside the crafter.
        // CraftingRecipe is an abstract class (not a proxyable interface); the event only
        // stores the recipe reference, so null is a faithful test input here.
        Inventory crafterInv =
                inventory(
                        InventoryType.CRAFTER,
                        9,
                        new Location(overworld, 0, 64, 0),
                        null,
                        new ItemStack[] {artifact, null, null, null, null, null, null, null, null});
        Crafter crafterState =
                BukkitServerTestSupport.proxy(
                        Crafter.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getInventory" -> crafterInv;
                                    case "getWorld" -> overworld;
                                    default -> null;
                                });
        CrafterCraftEvent crafterEvent =
                new CrafterCraftEvent(
                        block(overworld, Material.CRAFTER, crafterState),
                        null,
                        new ItemStack(Material.BREAD));
        guard.onCrafterCraft(crafterEvent);
        assertTrue(crafterEvent.isCancelled(), "automated crafter must not consume a protected input");

        Inventory normalCrafterInv =
                inventory(
                        InventoryType.CRAFTER,
                        9,
                        new Location(overworld, 0, 64, 0),
                        null,
                        new ItemStack[] {new ItemStack(Material.WHEAT), null, null, null, null, null, null, null, null});
        Crafter normalCrafterState =
                BukkitServerTestSupport.proxy(
                        Crafter.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getInventory" -> normalCrafterInv;
                                    case "getWorld" -> overworld;
                                    default -> null;
                                });
        CrafterCraftEvent normalCrafterEvent =
                new CrafterCraftEvent(
                        block(overworld, Material.CRAFTER, normalCrafterState),
                        null,
                        new ItemStack(Material.BREAD));
        guard.onCrafterCraft(normalCrafterEvent);
        assertFalse(normalCrafterEvent.isCancelled(), "normal automated crafting must be allowed");
    }

    // ------------------------------------------------------------------ inventory movement

    @Test
    void inventoryClickDragAndHopperMovesIntoProcessingSlotsAreDeniedButRescueIsAllowed() {
        RaidExtractedItemGuardListener guard = new RaidExtractedItemGuardListener();
        World overworld = world("world");
        PlayerFixture fixture = new PlayerFixture(overworld);
        RaidArtifactCatalog.ArtifactSpec spec = RaidArtifactCatalog.allSpecs().get(1);
        ItemStack artifact = extractedArtifact(spec);
        ItemStack bread = new ItemStack(Material.BREAD, 4);

        // Placing the cursor into furnace / brewing / workbench / crafter material slots.
        for (InventoryType type :
                List.of(
                        InventoryType.FURNACE,
                        InventoryType.BREWING,
                        InventoryType.WORKBENCH,
                        InventoryType.CRAFTING,
                        InventoryType.CRAFTER,
                        InventoryType.ANVIL,
                        InventoryType.SMITHING)) {
            Inventory top = inventory(type, 9, new Location(overworld, 0, 64, 0), null, null);
            Inventory bottom = inventory(InventoryType.PLAYER, 36, null, fixture.player, null);
            AtomicReference<ItemStack> cursor = new AtomicReference<>(artifact);
            InventoryClickEvent event =
                    new InventoryClickEvent(
                            view(fixture.player, top, bottom, cursor, new HashMap<>()),
                            InventoryType.SlotType.CONTAINER,
                            1,
                            ClickType.LEFT,
                            InventoryAction.PLACE_ALL);
            fixture.clearNotifications();
            guard.onInventoryClick(event);
            assertTrue(event.isCancelled(), type + " material slot placement must be denied");
            assertTrue(
                    fixture.notifications.stream().anyMatch(s -> s.contains("レイドアイテム")),
                    type + " placement denial must notify");
            assertArtifactPdcPreserved(artifact, spec);
        }

        // Normal cursor into a furnace stays allowed.
        {
            Inventory top = inventory(InventoryType.FURNACE, 3, new Location(overworld, 0, 64, 0), null, null);
            Inventory bottom = inventory(InventoryType.PLAYER, 36, null, fixture.player, null);
            AtomicReference<ItemStack> cursor = new AtomicReference<>(bread);
            InventoryClickEvent event =
                    new InventoryClickEvent(
                            view(fixture.player, top, bottom, cursor, new HashMap<>()),
                            InventoryType.SlotType.CONTAINER,
                            0,
                            ClickType.LEFT,
                            InventoryAction.PLACE_ALL);
            guard.onInventoryClick(event);
            assertFalse(event.isCancelled(), "normal furnace placement must be allowed");
        }

        // Storage chests are not processing inventories: storing an artifact stays allowed.
        {
            Inventory top = inventory(InventoryType.CHEST, 27, new Location(overworld, 0, 64, 0), null, null);
            Inventory bottom = inventory(InventoryType.PLAYER, 36, null, fixture.player, null);
            AtomicReference<ItemStack> cursor = new AtomicReference<>(artifact);
            InventoryClickEvent event =
                    new InventoryClickEvent(
                            view(fixture.player, top, bottom, cursor, new HashMap<>()),
                            InventoryType.SlotType.CONTAINER,
                            0,
                            ClickType.LEFT,
                            InventoryAction.PLACE_ALL);
            guard.onInventoryClick(event);
            assertFalse(event.isCancelled(), "storing an artifact in a chest must be allowed");
        }

        // Shift-click from the player inventory into a furnace is denied for protected items.
        {
            Inventory top = inventory(InventoryType.FURNACE, 3, new Location(overworld, 0, 64, 0), null, null);
            ItemStack[] bottomContents = new ItemStack[36];
            bottomContents[0] = artifact;
            Inventory bottom = inventory(InventoryType.PLAYER, 36, null, fixture.player, bottomContents);
            InventoryClickEvent event =
                    new InventoryClickEvent(
                            view(fixture.player, top, bottom, new AtomicReference<>(), new HashMap<>()),
                            InventoryType.SlotType.QUICKBAR,
                            3,
                            ClickType.SHIFT_LEFT,
                            InventoryAction.MOVE_TO_OTHER_INVENTORY);
            guard.onInventoryClick(event);
            assertTrue(event.isCancelled(), "shift-click into a furnace must be denied");
        }

        // Picking a protected item back OUT of a furnace slot is a rescue path and stays allowed.
        {
            ItemStack[] topContents = new ItemStack[3];
            topContents[0] = artifact;
            Inventory top =
                    inventory(InventoryType.FURNACE, 3, new Location(overworld, 0, 64, 0), null, topContents);
            Inventory bottom = inventory(InventoryType.PLAYER, 36, null, fixture.player, null);
            InventoryClickEvent event =
                    new InventoryClickEvent(
                            view(fixture.player, top, bottom, new AtomicReference<>(), new HashMap<>()),
                            InventoryType.SlotType.CONTAINER,
                            0,
                            ClickType.LEFT,
                            InventoryAction.PICKUP_ALL);
            guard.onInventoryClick(event);
            assertFalse(event.isCancelled(), "taking a protected item out of a furnace must be allowed");
        }

        // Hotbar swap of a protected item into a top processing slot is denied.
        {
            Inventory top = inventory(InventoryType.BREWING, 5, new Location(overworld, 0, 64, 0), null, null);
            Inventory bottom = inventory(InventoryType.PLAYER, 36, null, fixture.player, null);
            fixture.hotbar[4] = artifact;
            InventoryClickEvent event =
                    new InventoryClickEvent(
                            view(fixture.player, top, bottom, new AtomicReference<>(), new HashMap<>()),
                            InventoryType.SlotType.CONTAINER,
                            0,
                            ClickType.NUMBER_KEY,
                            InventoryAction.HOTBAR_SWAP,
                            4);
            guard.onInventoryClick(event);
            assertTrue(event.isCancelled(), "hotbar swap into a brewing stand must be denied");
            fixture.hotbar[4] = null;
        }

        // Dragging a protected cursor into a processing top is denied; dragging within
        // the player inventory or with a normal cursor is allowed.
        {
            Inventory top = inventory(InventoryType.FURNACE, 3, new Location(overworld, 0, 64, 0), null, null);
            Inventory bottom = inventory(InventoryType.PLAYER, 36, null, fixture.player, null);
            InventoryDragEvent drag =
                    new InventoryDragEvent(
                            view(fixture.player, top, bottom, new AtomicReference<>(), new HashMap<>()),
                            artifact,
                            artifact,
                            false,
                            Map.of(0, artifact));
            guard.onInventoryDrag(drag);
            assertTrue(drag.isCancelled(), "dragging an artifact into a furnace must be denied");

            InventoryDragEvent normalDrag =
                    new InventoryDragEvent(
                            view(fixture.player, top, bottom, new AtomicReference<>(), new HashMap<>()),
                            bread,
                            bread,
                            false,
                            Map.of(0, bread));
            guard.onInventoryDrag(normalDrag);
            assertFalse(normalDrag.isCancelled(), "normal drag into a furnace must be allowed");

            InventoryDragEvent bottomDrag =
                    new InventoryDragEvent(
                            view(fixture.player, top, bottom, new AtomicReference<>(), new HashMap<>()),
                            artifact,
                            artifact,
                            false,
                            Map.of(10, artifact));
            guard.onInventoryDrag(bottomDrag);
            assertFalse(bottomDrag.isCancelled(), "dragging within the player inventory must be allowed");
        }

        // Hopper / automation moves: into processing destinations denied, storage allowed,
        // moving OUT of a processing inventory allowed (rescue).
        Inventory chestSource =
                inventory(InventoryType.CHEST, 27, new Location(overworld, 0, 64, 0), null, null);
        Inventory furnaceDest =
                inventory(InventoryType.FURNACE, 3, new Location(overworld, 0, 64, 0), null, null);
        Inventory crafterDest =
                inventory(InventoryType.CRAFTER, 9, new Location(overworld, 0, 64, 0), null, null);
        Inventory chestDest =
                inventory(InventoryType.CHEST, 27, new Location(overworld, 2, 64, 0), null, null);

        InventoryMoveItemEvent intoFurnace = new InventoryMoveItemEvent(chestSource, artifact, furnaceDest, true);
        guard.onInventoryMoveItem(intoFurnace);
        assertTrue(intoFurnace.isCancelled(), "hopper into a furnace must be denied");

        InventoryMoveItemEvent intoCrafter = new InventoryMoveItemEvent(chestSource, artifact, crafterDest, true);
        guard.onInventoryMoveItem(intoCrafter);
        assertTrue(intoCrafter.isCancelled(), "hopper into a crafter must be denied");

        InventoryMoveItemEvent intoChest = new InventoryMoveItemEvent(chestSource, artifact, chestDest, true);
        guard.onInventoryMoveItem(intoChest);
        assertFalse(intoChest.isCancelled(), "hopper into plain storage must be allowed");

        InventoryMoveItemEvent outOfFurnace = new InventoryMoveItemEvent(furnaceDest, artifact, chestDest, true);
        guard.onInventoryMoveItem(outOfFurnace);
        assertFalse(outOfFurnace.isCancelled(), "hopper rescue out of a furnace must be allowed");

        InventoryMoveItemEvent normalIntoFurnace =
                new InventoryMoveItemEvent(chestSource, bread, furnaceDest, true);
        guard.onInventoryMoveItem(normalIntoFurnace);
        assertFalse(normalIntoFurnace.isCancelled(), "normal hopper input must be allowed");

        assertArtifactPdcPreserved(artifact, spec);
    }

    // ------------------------------------------------------------------ held exchange-return marker

    @Test
    void heldReturnMarkerCannotLeavePlayerInventoryButUnmarkedArtifactCanBeStored() {
        RaidExtractedItemGuardListener guard = new RaidExtractedItemGuardListener();
        World overworld = world("world");
        PlayerFixture fixture = new PlayerFixture(overworld);
        RaidArtifactCatalog.ArtifactSpec spec = RaidArtifactCatalog.allSpecs().get(1);
        ItemStack held = extractedArtifact(spec);
        var heldMeta = held.getItemMeta();
        assertNotNull(heldMeta);
        heldMeta.getPersistentDataContainer()
                .set(
                        RaidExtractedItemGuardListener.RETURN_MARKER_KEY,
                        PersistentDataType.STRING,
                        "raid:exchange:test-held:0");
        held.setItemMeta(heldMeta);
        assertTrue(RaidExtractedItemGuardListener.isHeldReturnMarker(held));
        ItemStack unmarked = extractedArtifact(spec);
        assertFalse(RaidExtractedItemGuardListener.isHeldReturnMarker(unmarked));

        // Placing the held cursor stack into a plain chest is denied (unmarked stays allowed).
        {
            Inventory top = inventory(InventoryType.CHEST, 27, new Location(overworld, 0, 64, 0), null, null);
            Inventory bottom = inventory(InventoryType.PLAYER, 36, null, fixture.player, null);
            InventoryClickEvent heldPlace =
                    new InventoryClickEvent(
                            view(fixture.player, top, bottom, new AtomicReference<>(held), new HashMap<>()),
                            InventoryType.SlotType.CONTAINER,
                            0,
                            ClickType.LEFT,
                            InventoryAction.PLACE_ALL);
            guard.onInventoryClick(heldPlace);
            assertTrue(heldPlace.isCancelled(), "held-marker placement into a chest must be denied");

            InventoryClickEvent plainPlace =
                    new InventoryClickEvent(
                            view(
                                    fixture.player,
                                    top,
                                    bottom,
                                    new AtomicReference<>(unmarked),
                                    new HashMap<>()),
                            InventoryType.SlotType.CONTAINER,
                            0,
                            ClickType.LEFT,
                            InventoryAction.PLACE_ALL);
            guard.onInventoryClick(plainPlace);
            assertFalse(plainPlace.isCancelled(), "unmarked artifact storage in a chest stays allowed");
        }

        // Shift-clicking the held stack from the player inventory into a chest is denied.
        {
            Inventory top = inventory(InventoryType.CHEST, 27, new Location(overworld, 0, 64, 0), null, null);
            ItemStack[] bottomContents = new ItemStack[36];
            bottomContents[0] = held;
            Inventory bottom = inventory(InventoryType.PLAYER, 36, null, fixture.player, bottomContents);
            InventoryClickEvent event =
                    new InventoryClickEvent(
                            view(fixture.player, top, bottom, new AtomicReference<>(), new HashMap<>()),
                            InventoryType.SlotType.QUICKBAR,
                            27,
                            ClickType.SHIFT_LEFT,
                            InventoryAction.MOVE_TO_OTHER_INVENTORY);
            guard.onInventoryClick(event);
            assertTrue(event.isCancelled(), "shift-click of a held-marker stack into a chest must be denied");
        }

        // Dragging the held cursor stack into a chest top is denied; within the player
        // inventory (raw slots beyond the top size) stays allowed.
        {
            Inventory top = inventory(InventoryType.CHEST, 27, new Location(overworld, 0, 64, 0), null, null);
            Inventory bottom = inventory(InventoryType.PLAYER, 36, null, fixture.player, null);
            InventoryDragEvent intoChest =
                    new InventoryDragEvent(
                            view(fixture.player, top, bottom, new AtomicReference<>(), new HashMap<>()),
                            held,
                            held,
                            false,
                            Map.of(0, held));
            guard.onInventoryDrag(intoChest);
            assertTrue(intoChest.isCancelled(), "dragging a held-marker stack into a chest must be denied");

            InventoryDragEvent withinPlayer =
                    new InventoryDragEvent(
                            view(fixture.player, top, bottom, new AtomicReference<>(), new HashMap<>()),
                            held,
                            held,
                            false,
                            Map.of(30, held));
            guard.onInventoryDrag(withinPlayer);
            assertFalse(withinPlayer.isCancelled(), "dragging within the player inventory stays allowed");
        }

        // Automation moving a held-marker stack into plain storage is denied.
        {
            Inventory chestSource =
                    inventory(InventoryType.CHEST, 27, new Location(overworld, 0, 64, 0), null, null);
            Inventory chestDest =
                    inventory(InventoryType.CHEST, 27, new Location(overworld, 2, 64, 0), null, null);
            InventoryMoveItemEvent move = new InventoryMoveItemEvent(chestSource, held, chestDest, true);
            guard.onInventoryMoveItem(move);
            assertTrue(move.isCancelled(), "hopper move of a held-marker stack must be denied");
        }

        assertArtifactPdcPreserved(held, spec);
    }

    // ------------------------------------------------------------------ patrol P2 regressions

    @Test
    void playerScreenShiftClickWithinPlayerInventoryAllowedButCraftingGridPlacementDenied() {
        RaidExtractedItemGuardListener guard = new RaidExtractedItemGuardListener();
        World overworld = world("world");
        PlayerFixture fixture = new PlayerFixture(overworld);
        RaidArtifactCatalog.ArtifactSpec spec = RaidArtifactCatalog.allSpecs().get(1);
        ItemStack artifact = extractedArtifact(spec);

        ItemStack[] bottomContents = new ItemStack[36];
        bottomContents[0] = artifact;

        // Player's own inventory screen: top is the 2x2 CRAFTING grid (size 5) held by the player.
        // A bottom shift-click there only rearranges hotbar <-> main inventory, so it is allowed.
        {
            Inventory top =
                    inventory(InventoryType.CRAFTING, 5, null, fixture.player, new ItemStack[5]);
            Inventory bottom =
                    inventory(InventoryType.PLAYER, 36, null, fixture.player, bottomContents);
            assertTrue(
                    RaidExtractedItemGuardListener.isPlayerSelfTop(top),
                    "player-held CRAFTING top must be recognised as the player's own screen");
            InventoryClickEvent event =
                    new InventoryClickEvent(
                            view(fixture.player, top, bottom, new AtomicReference<>(), new HashMap<>()),
                            InventoryType.SlotType.QUICKBAR,
                            5,
                            ClickType.SHIFT_LEFT,
                            InventoryAction.MOVE_TO_OTHER_INVENTORY);
            guard.onInventoryClick(event);
            assertFalse(
                    event.isCancelled(),
                    "shift-click within the player's own inventory must be allowed as safe storage");
        }

        // Contrast: a real workbench top is not player-held, so shift-click into its crafting
        // matrix stays denied.
        {
            Inventory top =
                    inventory(
                            InventoryType.WORKBENCH,
                            10,
                            new Location(overworld, 0, 64, 0),
                            blockState(overworld, Material.CRAFTING_TABLE),
                            null);
            Inventory bottom =
                    inventory(InventoryType.PLAYER, 36, null, fixture.player, bottomContents);
            assertFalse(RaidExtractedItemGuardListener.isPlayerSelfTop(top));
            InventoryClickEvent event =
                    new InventoryClickEvent(
                            view(fixture.player, top, bottom, new AtomicReference<>(), new HashMap<>()),
                            InventoryType.SlotType.QUICKBAR,
                            10,
                            ClickType.SHIFT_LEFT,
                            InventoryAction.MOVE_TO_OTHER_INVENTORY);
            guard.onInventoryClick(event);
            assertTrue(event.isCancelled(), "shift-click into a workbench matrix must be denied");
        }

        // Placing a protected cursor item into the player's own 2x2 grid is still denied.
        {
            Inventory top =
                    inventory(InventoryType.CRAFTING, 5, null, fixture.player, new ItemStack[5]);
            Inventory bottom = inventory(InventoryType.PLAYER, 36, null, fixture.player, null);
            AtomicReference<ItemStack> cursor = new AtomicReference<>(artifact);
            InventoryClickEvent event =
                    new InventoryClickEvent(
                            view(fixture.player, top, bottom, cursor, new HashMap<>()),
                            InventoryType.SlotType.CONTAINER,
                            1,
                            ClickType.LEFT,
                            InventoryAction.PLACE_ALL);
            guard.onInventoryClick(event);
            assertTrue(event.isCancelled(), "placing into the 2x2 crafting grid must be denied");
            assertArtifactPdcPreserved(artifact, spec);
        }

        // Picking a protected item back out of the 2x2 grid stays allowed (rescue path).
        {
            ItemStack[] topContents = new ItemStack[5];
            topContents[1] = artifact;
            Inventory top =
                    inventory(InventoryType.CRAFTING, 5, null, fixture.player, topContents);
            Inventory bottom = inventory(InventoryType.PLAYER, 36, null, fixture.player, null);
            InventoryClickEvent event =
                    new InventoryClickEvent(
                            view(fixture.player, top, bottom, new AtomicReference<>(), new HashMap<>()),
                            InventoryType.SlotType.CONTAINER,
                            1,
                            ClickType.LEFT,
                            InventoryAction.PICKUP_ALL);
            guard.onInventoryClick(event);
            assertFalse(event.isCancelled(), "taking an item out of the 2x2 grid must be allowed");
        }
    }

    @Test
    void helperExceptionsFailClosedForSneakCrafterAndHotbarSwap() {
        RaidExtractedItemGuardListener guard = new RaidExtractedItemGuardListener();
        World overworld = world("world");
        PlayerFixture fixture = new PlayerFixture(overworld);
        RaidArtifactCatalog.ArtifactSpec spec = RaidArtifactCatalog.allSpecs().get(0);
        ItemStack artifact = extractedArtifact(spec);

        // Sneak probe throwing -> treated as sneaking, so even a safe chest right-click with a
        // protected item in hand is denied (it might place/use the item instead of opening).
        fixture.sneakingThrows = true;
        fixture.clearNotifications();
        PlayerInteractEvent sneakFail =
                rightClickBlock(fixture.player, artifact, overworld, Material.CHEST);
        guard.onPlayerInteract(sneakFail);
        assertTrue(sneakFail.isCancelled(), "sneak-probe failure must fail closed");
        assertEquals(Event.Result.DENY, sneakFail.useItemInHand());
        assertTrue(fixture.notifications.stream().anyMatch(s -> s.contains("レイドアイテム")));
        fixture.sneakingThrows = false;
        PlayerInteractEvent sneakContrast =
                rightClickBlock(fixture.player, artifact, overworld, Material.CHEST);
        guard.onPlayerInteract(sneakContrast);
        assertTrue(
                sneakContrast.useItemInHand() != Event.Result.DENY,
                "non-sneaking chest open with a protected item must stay allowed");

        // Crafter state access throwing -> the automated craft is denied.
        Block throwingBlock =
                BukkitServerTestSupport.proxy(
                        Block.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getWorld" -> overworld;
                                    case "getType" -> Material.CRAFTER;
                                    case "getLocation" -> new Location(overworld, 0, 64, 0);
                                    case "getState" -> throw new RuntimeException(
                                            "stubbed crafter state failure");
                                    default -> null;
                                });
        CrafterCraftEvent crafterEvent =
                new CrafterCraftEvent(throwingBlock, null, new ItemStack(Material.BREAD));
        guard.onCrafterCraft(crafterEvent);
        assertTrue(crafterEvent.isCancelled(), "unreadable crafter inputs must fail closed");

        // Hotbar item access throwing during HOTBAR_SWAP into a processing top -> denied;
        // a readable normal hotbar item stays allowed.
        Inventory top = inventory(InventoryType.BREWING, 5, new Location(overworld, 0, 64, 0), null, null);
        Inventory bottom = inventory(InventoryType.PLAYER, 36, null, fixture.player, null);
        InventoryView hotbarView =
                view(fixture.player, top, bottom, new AtomicReference<>(), new HashMap<>());
        fixture.hotbarThrows = true;
        InventoryClickEvent hotbarFail =
                new InventoryClickEvent(
                        hotbarView,
                        InventoryType.SlotType.CONTAINER,
                        0,
                        ClickType.NUMBER_KEY,
                        InventoryAction.HOTBAR_SWAP,
                        4);
        guard.onInventoryClick(hotbarFail);
        assertTrue(hotbarFail.isCancelled(), "unreadable hotbar item must fail closed on HOTBAR_SWAP");
        fixture.hotbarThrows = false;
        fixture.hotbar[4] = new ItemStack(Material.BREAD, 1);
        InventoryClickEvent hotbarNormal =
                new InventoryClickEvent(
                        hotbarView,
                        InventoryType.SlotType.CONTAINER,
                        0,
                        ClickType.NUMBER_KEY,
                        InventoryAction.HOTBAR_SWAP,
                        4);
        guard.onInventoryClick(hotbarNormal);
        assertFalse(hotbarNormal.isCancelled(), "normal hotbar swap into a brewing stand must be allowed");
        fixture.hotbar[4] = null;
        assertArtifactPdcPreserved(artifact, spec);
    }

    @Test
    void overworldDropOfProtectedItemsIsCancelledButStorageOpeningAndNormalDropsStayAllowed() {
        RaidExtractedItemGuardListener guard = new RaidExtractedItemGuardListener();
        World overworld = world("world");
        World raidWorld = world("fugu_raid");
        PlayerFixture fixture = new PlayerFixture(overworld);
        RaidArtifactCatalog.ArtifactSpec spec = RaidArtifactCatalog.allSpecs().get(1);
        ItemStack artifact = extractedArtifact(spec);

        // Q-drop of an extracted artifact on the ground is an asset-loss path.
        fixture.clearNotifications();
        PlayerDropItemEvent drop =
                new PlayerDropItemEvent(fixture.player, droppedItem(artifact, overworld));
        guard.onPlayerDropItem(drop);
        assertTrue(drop.isCancelled(), "dropping an extracted artifact must be denied");
        assertTrue(
                fixture.notifications.stream().anyMatch(s -> s.contains("レイドアイテム")),
                "drop denial must notify the player");
        assertArtifactPdcPreserved(artifact, spec);

        // Tactical item and sealed tome drops are denied the same way.
        ItemStack medkit = extracted(RaidTacticalItems.createMedkit("run-1"));
        PlayerDropItemEvent medkitDrop =
                new PlayerDropItemEvent(fixture.player, droppedItem(medkit, overworld));
        guard.onPlayerDropItem(medkitDrop);
        assertTrue(medkitDrop.isCancelled(), "dropping a tactical item must be denied");
        assertTrue(RaidTacticalItems.isTacticalItem(medkit));

        ItemStack tome = extracted(RaidSealedTomeItems.createSealedTome("run-1", 2, false));
        PlayerDropItemEvent tomeDrop =
                new PlayerDropItemEvent(fixture.player, droppedItem(tome, overworld));
        guard.onPlayerDropItem(tomeDrop);
        assertTrue(tomeDrop.isCancelled(), "dropping a sealed tome must be denied");
        assertTrue(RaidSealedTomeItems.isSealedTome(tome));

        // Normal items drop as before.
        PlayerDropItemEvent breadDrop =
                new PlayerDropItemEvent(
                        fixture.player, droppedItem(new ItemStack(Material.BREAD, 1), overworld));
        guard.onPlayerDropItem(breadDrop);
        assertFalse(breadDrop.isCancelled(), "dropping a normal item must be allowed");

        // Inside fugu_raid the session guard owns drops, so this listener stays out.
        fixture.setWorld(raidWorld);
        fixture.clearNotifications();
        PlayerDropItemEvent raidDrop =
                new PlayerDropItemEvent(fixture.player, droppedItem(artifact, raidWorld));
        guard.onPlayerDropItem(raidDrop);
        assertFalse(raidDrop.isCancelled(), "raid-world drops must be left to the session guard");
        assertTrue(fixture.notifications.isEmpty());
        fixture.setWorld(overworld);

        // Inventory-screen Q-drop (DROP click on a bottom slot) of a protected item is denied,
        // while a normal item drop-click stays allowed.
        {
            ItemStack[] bottomContents = new ItemStack[36];
            bottomContents[0] = artifact;
            Inventory top =
                    inventory(InventoryType.CRAFTING, 5, null, fixture.player, new ItemStack[5]);
            Inventory bottom =
                    inventory(InventoryType.PLAYER, 36, null, fixture.player, bottomContents);
            InventoryClickEvent event =
                    new InventoryClickEvent(
                            view(fixture.player, top, bottom, new AtomicReference<>(), new HashMap<>()),
                            InventoryType.SlotType.QUICKBAR,
                            5,
                            ClickType.DROP,
                            InventoryAction.DROP_ONE_SLOT);
            guard.onInventoryClick(event);
            assertTrue(event.isCancelled(), "inventory Q-drop of a protected item must be denied");

            ItemStack[] breadContents = new ItemStack[36];
            breadContents[0] = new ItemStack(Material.BREAD, 1);
            Inventory breadBottom =
                    inventory(InventoryType.PLAYER, 36, null, fixture.player, breadContents);
            InventoryClickEvent breadEvent =
                    new InventoryClickEvent(
                            view(fixture.player, top, breadBottom, new AtomicReference<>(), new HashMap<>()),
                            InventoryType.SlotType.QUICKBAR,
                            5,
                            ClickType.DROP,
                            InventoryAction.DROP_ONE_SLOT);
            guard.onInventoryClick(breadEvent);
            assertFalse(breadEvent.isCancelled(), "inventory Q-drop of a normal item must be allowed");
        }

        // Clicking outside the window with a protected cursor stack (drop) is denied.
        {
            Inventory top =
                    inventory(InventoryType.CRAFTING, 5, null, fixture.player, new ItemStack[5]);
            Inventory bottom = inventory(InventoryType.PLAYER, 36, null, fixture.player, null);
            AtomicReference<ItemStack> cursor = new AtomicReference<>(artifact);
            InventoryClickEvent event =
                    new InventoryClickEvent(
                            view(fixture.player, top, bottom, cursor, new HashMap<>()),
                            InventoryType.SlotType.OUTSIDE,
                            -999,
                            ClickType.LEFT,
                            InventoryAction.DROP_ONE_CURSOR);
            guard.onInventoryClick(event);
            assertTrue(event.isCancelled(), "click-outside drop of a protected cursor must be denied");
            assertArtifactPdcPreserved(artifact, spec);
        }
    }

    // ------------------------------------------------------------------ raid world non-interference

    @Test
    void raidWorldOperationsAreNeverGuarded() {
        RaidExtractedItemGuardListener guard = new RaidExtractedItemGuardListener();
        World raidWorld = world("fugu_raid");
        PlayerFixture fixture = new PlayerFixture(raidWorld);
        RaidArtifactCatalog.ArtifactSpec spec = RaidArtifactCatalog.allSpecs().get(2);
        ItemStack artifact = extractedArtifact(spec);
        ItemStack medkit = extracted(RaidTacticalItems.createMedkit("run-1"));
        fixture.mainHand.set(artifact);

        PlayerInteractEvent interact =
                new PlayerInteractEvent(
                        fixture.player, Action.RIGHT_CLICK_AIR, artifact, null, BlockFace.NORTH,
                        EquipmentSlot.HAND);
        guard.onPlayerInteract(interact);
        assertTrue(
                interact.useItemInHand() != Event.Result.DENY,
                "raid-world interact must be left to raid listeners");

        BlockPlaceEvent place =
                new BlockPlaceEvent(
                        block(raidWorld, Material.RAW_GOLD),
                        blockState(raidWorld, Material.AIR),
                        block(raidWorld, Material.STONE),
                        artifact,
                        fixture.player,
                        true,
                        EquipmentSlot.HAND);
        guard.onBlockPlace(place);
        assertFalse(place.isCancelled(), "raid-world placement must be left to raid protection");

        PlayerItemConsumeEvent consume =
                new PlayerItemConsumeEvent(fixture.player, medkit, EquipmentSlot.HAND);
        guard.onPlayerItemConsume(consume);
        assertFalse(consume.isCancelled(), "raid-world tactical consume path must not be blocked here");

        // Prepare-craft inside the raid world keeps its result (session guard owns raid crafting).
        ItemStack[] matrix = new ItemStack[9];
        matrix[0] = artifact;
        AtomicReference<ItemStack> result = new AtomicReference<>(new ItemStack(Material.BREAD));
        CraftingInventory craftingInv = craftingInventory(matrix, result);
        guard.onPrepareItemCraft(
                new PrepareItemCraftEvent(craftingInv, simpleView(fixture.player, craftingInv), false));
        assertNotNull(result.get(), "raid-world prepare-craft must be untouched by this guard");
        assertEquals(Material.BREAD, result.get().getType());

        // Inventory click into a furnace located in the raid world stays untouched.
        Inventory top =
                inventory(InventoryType.FURNACE, 3, new Location(raidWorld, 0, 64, 0), null, null);
        Inventory bottom = inventory(InventoryType.PLAYER, 36, null, fixture.player, null);
        AtomicReference<ItemStack> cursor = new AtomicReference<>(artifact);
        InventoryClickEvent click =
                new InventoryClickEvent(
                        view(fixture.player, top, bottom, cursor, new HashMap<>()),
                        InventoryType.SlotType.CONTAINER,
                        0,
                        ClickType.LEFT,
                        InventoryAction.PLACE_ALL);
        guard.onInventoryClick(click);
        assertFalse(click.isCancelled(), "raid-world inventory clicks must be left to the session guard");

        // Hopper move with a raid-world destination stays untouched.
        Inventory source = inventory(InventoryType.CHEST, 27, new Location(raidWorld, 0, 64, 0), null, null);
        InventoryMoveItemEvent move = new InventoryMoveItemEvent(source, artifact, top, true);
        guard.onInventoryMoveItem(move);
        assertFalse(move.isCancelled(), "raid-world hopper moves must be left to the session guard");

        assertTrue(fixture.notifications.isEmpty(), "no ground denial notice may fire inside fugu_raid");
        assertArtifactPdcPreserved(artifact, spec);
    }

    // ------------------------------------------------------------------ safe storage over-block fix

    @Test
    void protectedHandStillOpensSafeStorageAndNormalBlocks() {
        RaidExtractedItemGuardListener guard = new RaidExtractedItemGuardListener();
        World overworld = world("world");
        PlayerFixture fixture = new PlayerFixture(overworld);
        RaidArtifactCatalog.ArtifactSpec lichSpec = artifactSpecById("t2_lich_phylactery");
        RaidArtifactCatalog.ArtifactSpec crownSpec = artifactSpecById("t3_vault_crown");
        ItemStack lichArtifact = extractedArtifact(lichSpec); // ENDER_EYE icon (throw risk)
        ItemStack crownArtifact = extractedArtifact(crownSpec); // RAW_GOLD_BLOCK icon (place risk)
        ItemStack key = extracted(RaidGimmickService.createRaidKey("run-1", 1));
        ItemStack medkit = extracted(RaidTacticalItems.createMedkit("run-1"));

        List<Material> safeBlocks =
                List.of(
                        Material.CHEST,
                        Material.TRAPPED_CHEST,
                        Material.ENDER_CHEST,
                        Material.BARREL,
                        Material.SHULKER_BOX,
                        Material.BLACK_SHULKER_BOX,
                        Material.OAK_DOOR,
                        Material.IRON_DOOR,
                        Material.OAK_TRAPDOOR,
                        Material.IRON_TRAPDOOR,
                        Material.OAK_FENCE_GATE,
                        Material.STONE_BUTTON,
                        Material.OAK_BUTTON,
                        Material.LEVER,
                        Material.WHITE_BED,
                        Material.NOTE_BLOCK,
                        Material.REPEATER,
                        Material.COMPARATOR,
                        Material.DAYLIGHT_DETECTOR,
                        Material.CAKE);
        for (Material safe : safeBlocks) {
            assertTrue(
                    RaidExtractedItemGuardListener.isSafeInteractBlock(safe),
                    safe + " must be classified as a safe interact block");
        }
        assertFalse(RaidExtractedItemGuardListener.isSafeInteractBlock(null));
        assertFalse(RaidExtractedItemGuardListener.isSafeInteractBlock(Material.AIR));

        // Every protected kind in hand: the chest must still open (no denial, no notice).
        for (ItemStack held : List.of(lichArtifact, crownArtifact, key, medkit)) {
            fixture.mainHand.set(held);
            for (Material safe : safeBlocks) {
                fixture.clearNotifications();
                PlayerInteractEvent event = rightClickBlock(fixture.player, held, overworld, safe);
                guard.onPlayerInteract(event);
                assertFalse(event.isCancelled(), held.getType() + " on " + safe + " must open normally");
                assertTrue(
                        event.useInteractedBlock() != Event.Result.DENY,
                        held.getType() + " on " + safe + " block interaction must stay allowed");
                assertTrue(
                        event.useItemInHand() != Event.Result.DENY,
                        held.getType() + " on " + safe + " item use must stay allowed");
                assertTrue(fixture.notifications.isEmpty(), "safe block use must not notify a denial");
            }
            assertTrue(RaidExtractedItemGuardListener.isProtectedItem(held), "held item stays protected");
        }
        assertArtifactPdcPreserved(lichArtifact, lichSpec);
        assertArtifactPdcPreserved(crownArtifact, crownSpec);
    }

    @Test
    void protectedHandDeniedOnDangerousBlocksAirThrowAndSneakPlacement() {
        RaidExtractedItemGuardListener guard = new RaidExtractedItemGuardListener();
        World overworld = world("world");
        PlayerFixture fixture = new PlayerFixture(overworld);
        RaidArtifactCatalog.ArtifactSpec lichSpec = artifactSpecById("t2_lich_phylactery");
        RaidArtifactCatalog.ArtifactSpec crownSpec = artifactSpecById("t3_vault_crown");
        ItemStack lichArtifact = extractedArtifact(lichSpec); // ENDER_EYE icon (throw risk)
        ItemStack crownArtifact = extractedArtifact(crownSpec); // RAW_GOLD_BLOCK icon (place risk)
        ItemStack key = extracted(RaidGimmickService.createRaidKey("run-1", 1));
        ItemStack medkit = extracted(RaidTacticalItems.createMedkit("run-1"));

        List<Material> dangerousBlocks =
                List.of(
                        Material.BREWING_STAND,
                        Material.FURNACE,
                        Material.SMOKER,
                        Material.BLAST_FURNACE,
                        Material.CAMPFIRE,
                        Material.SOUL_CAMPFIRE,
                        Material.CRAFTING_TABLE,
                        Material.CARTOGRAPHY_TABLE,
                        Material.LOOM,
                        Material.STONECUTTER,
                        Material.GRINDSTONE,
                        Material.SMITHING_TABLE,
                        Material.ANVIL,
                        Material.CHIPPED_ANVIL,
                        Material.DAMAGED_ANVIL,
                        Material.ENCHANTING_TABLE,
                        Material.CRAFTER,
                        Material.JUKEBOX,
                        Material.LECTERN,
                        Material.FLOWER_POT,
                        Material.DECORATED_POT,
                        Material.COMPOSTER,
                        Material.BEACON,
                        Material.DISPENSER,
                        Material.DROPPER,
                        Material.STONE,
                        Material.GRASS_BLOCK);
        for (Material dangerous : dangerousBlocks) {
            assertFalse(
                    RaidExtractedItemGuardListener.isSafeInteractBlock(dangerous),
                    dangerous + " must not be classified as a safe interact block");
        }

        // Every protected kind in hand: dangerous / placement-target blocks stay denied.
        for (ItemStack held : List.of(lichArtifact, crownArtifact, key, medkit)) {
            fixture.mainHand.set(held);
            for (Material dangerous : dangerousBlocks) {
                fixture.clearNotifications();
                PlayerInteractEvent event =
                        rightClickBlock(fixture.player, held, overworld, dangerous);
                guard.onPlayerInteract(event);
                assertTrue(
                        event.isCancelled(), held.getType() + " on " + dangerous + " must be denied");
                assertEquals(Event.Result.DENY, event.useInteractedBlock(), dangerous.toString());
                assertEquals(Event.Result.DENY, event.useItemInHand(), dangerous.toString());
                assertTrue(
                        fixture.notifications.stream().anyMatch(s -> s.contains("レイドアイテム")),
                        dangerous + " denial must notify");
            }
        }

        // Ender-eye throw into the air stays denied even though a chest would have opened.
        for (ItemStack held : List.of(lichArtifact, crownArtifact)) {
            fixture.mainHand.set(held);
            fixture.clearNotifications();
            PlayerInteractEvent air =
                    new PlayerInteractEvent(
                            fixture.player, Action.RIGHT_CLICK_AIR, held, null, BlockFace.NORTH,
                            EquipmentSlot.HAND);
            guard.onPlayerInteract(air);
            assertTrue(air.isCancelled(), held.getType() + " right-click air must be denied");
            assertEquals(Event.Result.DENY, air.useItemInHand());
        }

        // Sneaking bypasses the block interaction and tries to place/use the held item instead,
        // so even a chest stays denied while sneaking; standing up re-opens it normally.
        fixture.mainHand.set(crownArtifact);
        fixture.sneaking.set(true);
        fixture.clearNotifications();
        PlayerInteractEvent sneakChest = rightClickBlock(fixture.player, crownArtifact, overworld, Material.CHEST);
        guard.onPlayerInteract(sneakChest);
        assertTrue(sneakChest.isCancelled(), "sneak placement against a chest must be denied");
        assertEquals(Event.Result.DENY, sneakChest.useInteractedBlock());
        PlayerInteractEvent sneakEnderChest =
                rightClickBlock(fixture.player, lichArtifact, overworld, Material.ENDER_CHEST);
        guard.onPlayerInteract(sneakEnderChest);
        assertTrue(sneakEnderChest.isCancelled(), "sneak use against an ender chest must be denied");
        fixture.sneaking.set(false);
        fixture.clearNotifications();
        PlayerInteractEvent standingChest =
                rightClickBlock(fixture.player, crownArtifact, overworld, Material.CHEST);
        guard.onPlayerInteract(standingChest);
        assertFalse(standingChest.isCancelled(), "standing chest open must be allowed again");
        assertTrue(fixture.notifications.isEmpty(), "standing chest open must not notify");

        // Normal items keep vanilla behaviour even on dangerous blocks.
        ItemStack bread = new ItemStack(Material.BREAD, 1);
        fixture.mainHand.set(bread);
        fixture.clearNotifications();
        PlayerInteractEvent breadFurnace =
                rightClickBlock(fixture.player, bread, overworld, Material.FURNACE);
        guard.onPlayerInteract(breadFurnace);
        assertFalse(breadFurnace.isCancelled(), "normal bread on a furnace must be allowed");
        assertTrue(
                breadFurnace.useItemInHand() != Event.Result.DENY, "normal item use must stay allowed");
        assertTrue(fixture.notifications.isEmpty(), "normal item use must not notify");

        assertArtifactPdcPreserved(lichArtifact, lichSpec);
        assertArtifactPdcPreserved(crownArtifact, crownSpec);
        assertTrue(RaidGimmickService.isRaidKey(key), "raid key identity must survive denials");
        assertTrue(RaidTacticalItems.isTacticalItem(medkit), "medkit identity must survive denials");
    }
}
