package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests for {@link RaidParty}, {@link RaidLobbyService}, {@link RaidLobbyGui}, and {@link RaidLobbyGuiListener}. */
final class RaidPartyAndLobbyGuiTest {
    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID P2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID P3 = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final UUID P4 = UUID.fromString("00000000-0000-0000-0000-000000000004");
    private static final UUID P5 = UUID.fromString("00000000-0000-0000-0000-000000000005");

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

    @Test
    void partyEnforcesMaxFourMembersInviteTtlTierResetAndLeaderPromotion() {
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        RaidLobbyService lobby = new RaidLobbyService(clock::get);

        assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobby.createParty(P1));
        assertEquals(
                RaidLobbyService.ActionOutcome.ALREADY_IN_PARTY, lobby.createParty(P1));
        RaidParty party = lobby.partyOf(P1);
        assertNotNull(party);
        assertTrue(party.isLeader(P1));
        assertTrue(party.isAllReady(), "solo leader starts ready");

        // Invite TTL expiry check (60s)
        assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobby.invitePlayer(P1, P2));
        clock.addAndGet(RaidParty.INVITE_TTL_NANOS + 1L);
        assertEquals(RaidLobbyService.ActionOutcome.INVITE_NOT_FOUND, lobby.joinParty(P2, P1));

        // Fresh invites for P2, P3, P4 -> max 4 members
        for (UUID member : List.of(P2, P3, P4)) {
            assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobby.invitePlayer(P1, member));
            assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobby.joinParty(member, P1));
        }
        assertEquals(4, party.memberCount());
        assertTrue(party.isFull());
        assertEquals(RaidLobbyService.ActionOutcome.PARTY_FULL, lobby.invitePlayer(P1, P5));
        assertFalse(party.isAllReady(), "new members start not ready");

        // Non-leader cannot change tier or kick
        assertEquals(
                RaidLobbyService.ActionOutcome.NOT_LEADER,
                lobby.selectTier(P2, RaidTier.TIER_2));
        assertEquals(RaidLobbyService.ActionOutcome.NOT_LEADER, lobby.kickMember(P2, P3));

        // Ready up all members
        assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobby.toggleReady(P2));
        assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobby.toggleReady(P3));
        assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobby.toggleReady(P4));
        assertTrue(party.isAllReady());

        // Changing tier resets non-leader ready flags
        assertEquals(
                RaidLobbyService.ActionOutcome.SUCCESS,
                lobby.selectTier(P1, RaidTier.TIER_3));
        assertEquals(RaidTier.TIER_3, party.selectedTier());
        assertTrue(party.isReady(P1));
        assertFalse(party.isReady(P2));
        assertFalse(party.isAllReady());

        // Kick P4
        assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobby.kickMember(P1, P4));
        assertNull(lobby.partyOf(P4));
        assertEquals(3, party.memberCount());

        // Leader leaves -> promotes P2; quit cleanup removes P2/P3 cleanly
        assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobby.leaveParty(P1));
        assertNull(lobby.partyOf(P1));
        assertTrue(party.isLeader(P2));
        assertEquals(2, party.memberCount());

        lobby.onPlayerQuit(P2);
        lobby.onPlayerQuit(P3);
        assertEquals(0, lobby.activePartyCount());
    }

    @Test
    void lobbyGuiFollowsMinecraftDesignSystemAndHandlesClickAndDragSafely(@TempDir Path tempDir) {
        Server previous =
                BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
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
                                (p, k, b, c) ->
                                        RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        new RaidRecoveryStore(
                                tempDir.resolve("pending-recoveries.yml"),
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        RaidLobbyService lobbyService = new RaidLobbyService();
        RaidLobbyGui gui = new RaidLobbyGui(lobbyService, runService);
        RaidLobbyGuiListener listener = new RaidLobbyGuiListener(lobbyService, gui, runService);

        try {
            // Title matches GOLD + BOLD 'ふぐレイド ロビー'
            assertEquals(NamedTextColor.GOLD, RaidLobbyGui.TITLE.color());
            assertEquals(
                    TextDecoration.State.TRUE,
                    RaidLobbyGui.TITLE.decoration(TextDecoration.BOLD));
            assertEquals(
                    "ふぐレイド ロビー",
                    PlainTextComponentSerializer.plainText().serialize(RaidLobbyGui.TITLE));

            RaidLobbyHolder holder = new RaidLobbyHolder(P1);
            ItemStack[] contents = new ItemStack[RaidLobbyGui.GUI_SIZE];
            Inventory inv = arrayInventory(holder, contents);
            holder.setInventory(inv);
            gui.populateInventory(P1, inv);

            // Verify filler panes & close button & non-italic display names
            assertEquals(Material.GRAY_STAINED_GLASS_PANE, contents[0].getType());
            assertEquals(
                    TextDecoration.State.FALSE,
                    contents[0].getItemMeta().displayName().decoration(TextDecoration.ITALIC));

            ItemStack close = contents[RaidLobbyGui.SLOT_CLOSE];
            assertEquals(Material.BARRIER, close.getType());
            assertEquals(NamedTextColor.RED, close.getItemMeta().displayName().color());
            assertEquals("close", RaidLobbyGui.readAction(close));

            // Verify Tier 1/2/3 buttons
            assertEquals("tier:TIER_1", RaidLobbyGui.readAction(contents[RaidLobbyGui.SLOT_TIER_1]));
            assertEquals("tier:TIER_2", RaidLobbyGui.readAction(contents[RaidLobbyGui.SLOT_TIER_2]));
            assertEquals("tier:TIER_3", RaidLobbyGui.readAction(contents[RaidLobbyGui.SLOT_TIER_3]));
            for (int slot :
                    new int[] {
                        RaidLobbyGui.SLOT_INFO,
                        RaidLobbyGui.SLOT_TIER_1,
                        RaidLobbyGui.SLOT_TIER_2,
                        RaidLobbyGui.SLOT_TIER_3,
                        RaidLobbyGui.SLOT_STATS_PREVIEW,
                        RaidLobbyGui.SLOT_PARTY_ACTION,
                        RaidLobbyGui.SLOT_READY_TOGGLE,
                        RaidLobbyGui.SLOT_START_RAID,
                        RaidLobbyGui.SLOT_CLOSE
                    }) {
                ItemMeta meta = contents[slot].getItemMeta();
                assertNotNull(meta.displayName());
                assertEquals(
                        TextDecoration.State.FALSE,
                        meta.displayName().decoration(TextDecoration.ITALIC),
                        "slot " + slot + " displayName must disable italic");
            }

            // Click & drag events inside RaidLobbyHolder must be cancelled and dispatch actions.
            AtomicInteger closes = new AtomicInteger();
            Player player =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getUniqueId" -> P1;
                                        case "getName" -> "fugubot1";
                                        case "isOnline" -> true;
                                        case "closeInventory" -> {
                                            closes.incrementAndGet();
                                            yield null;
                                        }
                                        default -> null;
                                    });
            InventoryView view = inventoryView(player, inv);

            InventoryClickEvent tierClick =
                    new InventoryClickEvent(
                            view,
                            InventoryType.SlotType.CONTAINER,
                            RaidLobbyGui.SLOT_TIER_3,
                            ClickType.LEFT,
                            InventoryAction.PICKUP_ALL);
            listener.onInventoryClick(tierClick);
            assertTrue(tierClick.isCancelled(), "lobby GUI click must cancel item movement");
            assertEquals(RaidTier.TIER_3, lobbyService.preferredTier(P1));

            InventoryDragEvent drag =
                    new InventoryDragEvent(
                            view,
                            null,
                            new ItemStack(Material.DIAMOND, 1),
                            false,
                            java.util.Map.of(0, new ItemStack(Material.DIAMOND, 1)));
            listener.onInventoryDrag(drag);
            assertTrue(drag.isCancelled(), "lobby GUI drag must be cancelled");

            InventoryClickEvent closeClick =
                    new InventoryClickEvent(
                            view,
                            InventoryType.SlotType.CONTAINER,
                            RaidLobbyGui.SLOT_CLOSE,
                            ClickType.LEFT,
                            InventoryAction.PICKUP_ALL);
            listener.onInventoryClick(closeClick);
            assertTrue(closeClick.isCancelled());
            assertEquals(1, closes.get());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(previous);
        }
    }

    @Test
    void wave1aRegressionsSoloStartNoPartyPersistOfflineAndInRaidRejected(@TempDir Path tempDir) {
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        org.bukkit.World overworld =
                BukkitServerTestSupport.proxy(
                        org.bukkit.World.class,
                        (m, a) -> "getName".equals(m.getName()) ? "world" : null);
        org.bukkit.World raidWorld =
                BukkitServerTestSupport.proxy(
                        org.bukkit.World.class,
                        (m, a) -> "getName".equals(m.getName()) ? "fugu_raid" : null);

        List<String> p1Messages = new java.util.ArrayList<>();
        List<String> p2Messages = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicReference<org.bukkit.World> p1World =
                new java.util.concurrent.atomic.AtomicReference<>(overworld);
        java.util.concurrent.atomic.AtomicReference<org.bukkit.World> p2World =
                new java.util.concurrent.atomic.AtomicReference<>(overworld);
        java.util.concurrent.atomic.AtomicBoolean p2Online =
                new java.util.concurrent.atomic.AtomicBoolean(false);

        Player p1 =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> P1;
                                    case "getName" -> "p1";
                                    case "isOnline" -> true;
                                    case "getWorld" -> p1World.get();
                                    case "hasPermission" -> true;
                                    case "sendMessage" -> {
                                        if (a.length > 0 && a[0] != null) {
                                            p1Messages.add(String.valueOf(a[0]));
                                        }
                                        yield null;
                                    }
                                    default -> null;
                                });
        Player p2 =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> P2;
                                    case "getName" -> "p2";
                                    case "isOnline" -> p2Online.get();
                                    case "getWorld" -> p2World.get();
                                    case "hasPermission" -> true;
                                    case "sendMessage" -> {
                                        if (a.length > 0 && a[0] != null) {
                                            p2Messages.add(String.valueOf(a[0]));
                                        }
                                        yield null;
                                    }
                                    default -> null;
                                });

        Server testServer =
                BukkitServerTestSupport.server(
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getPlayer" -> {
                                        Object arg = a.length > 0 ? a[0] : null;
                                        if (P1.equals(arg) || "p1".equals(arg)) yield p1;
                                        if (P2.equals(arg) || "p2".equals(arg)) {
                                            yield p2Online.get() ? p2 : null;
                                        }
                                        yield null;
                                    }
                                    case "getPlayerExact" -> {
                                        Object arg = a.length > 0 ? a[0] : null;
                                        if ("p1".equals(arg)) yield p1;
                                        if ("p2".equals(arg)) yield p2Online.get() ? p2 : null;
                                        yield null;
                                    }
                                    case "getOfflinePlayer" -> {
                                        Object arg = a.length > 0 ? a[0] : null;
                                        org.bukkit.OfflinePlayer off =
                                                BukkitServerTestSupport.proxy(
                                                        org.bukkit.OfflinePlayer.class,
                                                        (om, oa) ->
                                                                "getName".equals(om.getName())
                                                                        ? (P2.equals(arg) ? "p2" : "p1")
                                                                        : null);
                                        yield off;
                                    }
                                    default -> {
                                        try {
                                            yield m.invoke(delegate, a);
                                        } catch (Exception ex) {
                                            yield null;
                                        }
                                    }
                                });

        Server previous = BukkitServerTestSupport.install(testServer);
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
                                (p, k, b, c) ->
                                        RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        new RaidRecoveryStore(
                                tempDir.resolve("pending-recoveries.yml"),
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        RaidLobbyService lobbyService = new RaidLobbyService();
        RaidLobbyGui gui = new RaidLobbyGui(lobbyService, runService);
        RaidLobbyGuiListener listener = new RaidLobbyGuiListener(lobbyService, gui, runService);
        RaidCommand command = new RaidCommand(worldService, runService, null, lobbyService, gui);

        try {
            // P1-2: Solo GUI start must not leave behind a persistent 1-player party.
            listener.dispatchAction(p1, "raid:start");
            assertNull(lobbyService.partyOf(P1), "solo GUI start must not create a party");

            // P1-1: Offline member blocks startPartyRun instead of skipping.
            assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobbyService.createParty(P1));
            assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobbyService.invitePlayer(P1, P2));
            assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobbyService.joinParty(P2, P1));
            assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobbyService.toggleReady(P2));
            RaidParty party = lobbyService.partyOf(P1);
            assertNotNull(party);
            p2Online.set(false);
            p1Messages.clear();
            assertFalse(runService.startPartyRun(party, RaidTier.TIER_1, null));
            assertFalse(runService.isBusy());
            assertTrue(p1Messages.stream().anyMatch(msg -> msg.contains("オフライン")));

            // P1-1: Member already inside raid world blocks startPartyRun and /raid start.
            p2Online.set(true);
            p2World.set(raidWorld);
            p1Messages.clear();
            assertFalse(runService.startPartyRun(party, RaidTier.TIER_1, null));
            assertTrue(p1Messages.stream().anyMatch(msg -> msg.contains("既にレイド内")));
            p2World.set(overworld);

            // P1-1: /raid party create/invite/join reject players inside raid world.
            assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobbyService.leaveParty(P2));
            assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobbyService.leaveParty(P1));
            p1World.set(raidWorld);
            command.onCommand(p1, null, "raid", new String[] {"party", "create"});
            assertNull(lobbyService.partyOf(P1), "in-raid player must not create a party");
            p1World.set(overworld);
            command.onCommand(p1, null, "raid", new String[] {"party", "create"});
            assertNotNull(lobbyService.partyOf(P1));
            p2World.set(raidWorld);
            p1Messages.clear();
            command.onCommand(p1, null, "raid", new String[] {"party", "invite", "p2"});
            assertTrue(p1Messages.stream().anyMatch(msg -> msg.contains("レイド内")));
            p2Messages.clear();
            command.onCommand(p2, null, "raid", new String[] {"party", "join", "p1"});
            assertNull(lobbyService.partyOf(P2));
            assertTrue(p2Messages.stream().anyMatch(msg -> msg.contains("レイド内")));
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(previous);
        }
    }

    private static Inventory arrayInventory(InventoryHolder holder, ItemStack[] contents) {
        return BukkitServerTestSupport.proxy(
                Inventory.class,
                (m, a) ->
                        switch (m.getName()) {
                            case "getHolder" -> holder;
                            case "getSize" -> contents.length;
                            case "getType" -> InventoryType.CHEST;
                            case "getItem" -> contents[(Integer) a[0]];
                            case "setItem" -> {
                                contents[(Integer) a[0]] = (ItemStack) a[1];
                                yield null;
                            }
                            default -> null;
                        });
    }

    private static InventoryView inventoryView(Player viewer, Inventory top) {
        Inventory bottom = arrayInventory(viewer, new ItemStack[36]);
        return BukkitServerTestSupport.proxy(
                InventoryView.class,
                (m, a) ->
                        switch (m.getName()) {
                            case "getPlayer" -> viewer;
                            case "getTopInventory" -> top;
                            case "getBottomInventory" -> bottom;
                            case "getType" -> InventoryType.CHEST;
                            case "getItem" -> {
                                int raw = (Integer) a[0];
                                yield raw < top.getSize() ? top.getItem(raw) : null;
                            }
                            case "getInventory" -> ((Integer) a[0]) < top.getSize() ? top : bottom;
                            case "convertSlot" -> a[0];
                            case "getSlotType" -> InventoryType.SlotType.CONTAINER;
                            default -> null;
                        });
    }
}
