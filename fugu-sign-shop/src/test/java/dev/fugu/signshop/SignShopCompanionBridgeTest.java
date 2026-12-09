package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.signshop.SignShopWireCodec.Action;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SignShopCompanionBridgeTest {

    @TempDir Path tempDir;

    @Test
    void baitAndSwitchAndHighRiskTwoStepArmingAreEnforcedServerSide() throws Exception {
        ShopStore store = new ShopStore(new File(tempDir.toFile(), "shops1.yml"), Logger.getAnonymousLogger());
        UUID ownerId = UUID.randomUUID();
        UUID buyerId = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();

        ItemStack diamond = fakeItem(Material.DIAMOND, false);
        ShopRecord normalShop =
                new ShopRecord(
                        shopId,
                        ownerId,
                        "OwnerA",
                        "world",
                        10,
                        64,
                        20,
                        10,
                        64,
                        19,
                        diamond,
                        50_000L,
                        ShopMode.SELL,
                        PricingMode.MANUAL,
                        null,
                        null,
                        false,
                        8);
        store.indexForTest(normalShop);

        AtomicLong now = new AtomicLong(10_000L);
        RecordingDelegate delegate = new RecordingDelegate();
        SignShopCompanionBridge bridge =
                new SignShopCompanionBridge(
                        null,
                        store,
                        null,
                        null,
                        2,
                        2,
                        Logger.getAnonymousLogger(),
                        Runnable::run,
                        Runnable::run,
                        id -> 500_000L,
                        delegate,
                        now::get);

        Player buyer = fakePlayer(buyerId, "BuyerB", false, true);
        assertTrue(bridge.isCompanionCapable(buyer));

        // 1. Bait-and-switch: stale expectedTermsToken is rejected
        bridge.handleAction(
                buyer,
                new Action(
                        SignShopWireCodec.ACT_TRADE_REMOTE,
                        SignShopWireCodec.TAB_BROWSE,
                        "",
                        "",
                        "",
                        0,
                        shopId.toString(),
                        1,
                        "",
                        "",
                        0L,
                        "SELL|MANUAL|100|wronghash",
                        false,
                        "",
                        0,
                        0,
                        0));
        assertEquals(0, delegate.tradeCalls, "stale terms must reject trade");
        assertEquals(1, delegate.sentPackets.size());

        // 2. Valid terms execute trade after rate-limit window
        now.addAndGet(200L);
        String validToken = SignShopCompanionBridge.computeTermsToken(normalShop, null);
        bridge.handleAction(
                buyer,
                new Action(
                        SignShopWireCodec.ACT_TRADE_REMOTE,
                        SignShopWireCodec.TAB_BROWSE,
                        "",
                        "",
                        "",
                        0,
                        shopId.toString(),
                        16,
                        "",
                        "",
                        0L,
                        validToken,
                        false,
                        "",
                        0,
                        0,
                        0));
        assertEquals(1, delegate.tradeCalls);
        assertEquals(16, delegate.lastTradeQty);

        // 3. High-risk item requires 2-step arming (300ms..5s) and forces qty=1
        UUID riskShopId = UUID.randomUUID();
        ItemStack namedSword = fakeItem(Material.DIAMOND_SWORD, true);
        ShopRecord riskShop =
                new ShopRecord(
                        riskShopId,
                        ownerId,
                        "OwnerA",
                        "world",
                        12,
                        64,
                        20,
                        12,
                        64,
                        19,
                        namedSword,
                        100_000L,
                        ShopMode.SELL,
                        PricingMode.MANUAL,
                        null,
                        null,
                        false,
                        2);
        store.indexForTest(riskShop);
        String riskToken = SignShopCompanionBridge.computeTermsToken(riskShop, null);

        // First click arms only
        now.addAndGet(200L);
        bridge.handleAction(
                buyer,
                new Action(
                        SignShopWireCodec.ACT_TRADE_REMOTE,
                        SignShopWireCodec.TAB_BROWSE,
                        "",
                        "",
                        "",
                        0,
                        riskShopId.toString(),
                        16,
                        "",
                        "",
                        0L,
                        riskToken,
                        true,
                        "",
                        0,
                        0,
                        0));
        assertEquals(1, delegate.tradeCalls, "first click on high-risk must only arm");

        // Second click too fast (<300ms) is ignored
        now.addAndGet(200L);
        bridge.handleAction(
                buyer,
                new Action(
                        SignShopWireCodec.ACT_TRADE_REMOTE,
                        SignShopWireCodec.TAB_BROWSE,
                        "",
                        "",
                        "",
                        0,
                        riskShopId.toString(),
                        16,
                        "",
                        "",
                        0L,
                        riskToken,
                        true,
                        "",
                        0,
                        0,
                        0));
        assertEquals(1, delegate.tradeCalls, "bounce <300ms must not fire");

        // Second click after 400ms WITHOUT confirmed=true must NOT execute (re-arms instead)
        now.addAndGet(400L);
        bridge.handleAction(
                buyer,
                new Action(
                        SignShopWireCodec.ACT_TRADE_REMOTE,
                        SignShopWireCodec.TAB_BROWSE,
                        "",
                        "",
                        "",
                        0,
                        riskShopId.toString(),
                        16,
                        "",
                        "",
                        0L,
                        riskToken,
                        false,
                        "",
                        0,
                        0,
                        0));
        assertEquals(1, delegate.tradeCalls, "unconfirmed second click on high-risk must not fire");

        // Confirmed click after 400ms executes with clamped qty=1
        now.addAndGet(400L);
        bridge.handleAction(
                buyer,
                new Action(
                        SignShopWireCodec.ACT_TRADE_REMOTE,
                        SignShopWireCodec.TAB_BROWSE,
                        "",
                        "",
                        "",
                        0,
                        riskShopId.toString(),
                        16,
                        "",
                        "",
                        0L,
                        riskToken,
                        true,
                        "",
                        0,
                        0,
                        0));
        assertEquals(2, delegate.tradeCalls);
        assertEquals(1, delegate.lastTradeQty, "high-risk must clamp qty to 1");

        // Player without fugu.signshop.use permission has C2S dropped
        Player denied = fakePlayer(UUID.randomUUID(), "Denied", false, true, false);
        int packetsBefore = delegate.sentPackets.size();
        now.addAndGet(200L);
        bridge.handleAction(
                denied,
                new Action(
                        SignShopWireCodec.ACT_TRADE_REMOTE,
                        SignShopWireCodec.TAB_BROWSE,
                        "",
                        "",
                        "",
                        0,
                        shopId.toString(),
                        1,
                        "",
                        "",
                        0L,
                        validToken,
                        false,
                        "",
                        0,
                        0,
                        0));
        assertEquals(2, delegate.tradeCalls, "player lacking fugu.signshop.use must not trade");
        assertEquals(packetsBefore, delegate.sentPackets.size());
    }

    @Test
    void nonOwnerCannotSaveOrDeleteAndClassicToggleDisablesCompanion() throws Exception {
        ShopStore store = new ShopStore(new File(tempDir.toFile(), "shops2.yml"), Logger.getAnonymousLogger());
        UUID ownerId = UUID.randomUUID();
        UUID strangerId = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();

        ShopRecord shop =
                new ShopRecord(
                        shopId,
                        ownerId,
                        "OwnerA",
                        "world",
                        1,
                        64,
                        2,
                        1,
                        64,
                        1,
                        fakeItem(Material.EMERALD, false),
                        10_000L,
                        ShopMode.SELL,
                        PricingMode.MANUAL,
                        null,
                        null,
                        false,
                        4);
        store.indexForTest(shop);

        AtomicLong now = new AtomicLong(20_000L);
        RecordingDelegate delegate = new RecordingDelegate();
        SignShopCompanionBridge bridge =
                new SignShopCompanionBridge(
                        null,
                        store,
                        null,
                        null,
                        2,
                        2,
                        Logger.getAnonymousLogger(),
                        Runnable::run,
                        Runnable::run,
                        id -> 100_000L,
                        delegate,
                        now::get);

        Player stranger = fakePlayer(strangerId, "Stranger", false, true);
        bridge.handleAction(
                stranger,
                new Action(
                        SignShopWireCodec.ACT_MANAGE_SAVE,
                        SignShopWireCodec.TAB_MANAGE,
                        "",
                        "",
                        "",
                        0,
                        shopId.toString(),
                        0,
                        "BUY",
                        "MANUAL",
                        5_000L,
                        "",
                        true,
                        "",
                        0,
                        0,
                        0));
        assertEquals(0, delegate.updateCalls, "stranger must not update shop");

        now.addAndGet(200L);
        bridge.handleAction(
                stranger,
                new Action(
                        SignShopWireCodec.ACT_MANAGE_DELETE,
                        SignShopWireCodec.TAB_MANAGE,
                        "",
                        "",
                        "",
                        0,
                        shopId.toString(),
                        0,
                        "",
                        "",
                        0L,
                        "",
                        true,
                        "",
                        0,
                        0,
                        0));
        assertEquals(0, delegate.deleteCalls, "stranger must not delete shop");

        // Owner delete requires confirmed=true
        Player owner = fakePlayer(ownerId, "OwnerA", false, true);
        bridge.handleAction(
                owner,
                new Action(
                        SignShopWireCodec.ACT_MANAGE_DELETE,
                        SignShopWireCodec.TAB_MANAGE,
                        "",
                        "",
                        "",
                        0,
                        shopId.toString(),
                        0,
                        "",
                        "",
                        0L,
                        "",
                        false,
                        "",
                        0,
                        0,
                        0));
        assertEquals(0, delegate.deleteCalls, "unconfirmed delete must be rejected");

        now.addAndGet(200L);
        bridge.handleAction(
                owner,
                new Action(
                        SignShopWireCodec.ACT_MANAGE_DELETE,
                        SignShopWireCodec.TAB_MANAGE,
                        "",
                        "",
                        "",
                        0,
                        shopId.toString(),
                        0,
                        "",
                        "",
                        0L,
                        "",
                        true,
                        "",
                        0,
                        0,
                        0));
        assertEquals(1, delegate.deleteCalls);

        // Classic toggle disables companion detection and sends closed snapshot
        assertTrue(bridge.isCompanionCapable(owner));
        assertTrue(bridge.toggleClassic(owner));
        assertFalse(bridge.isCompanionCapable(owner));
        assertFalse(bridge.toggleClassic(owner));
        assertTrue(bridge.isCompanionCapable(owner));

        // Wire roundtrip check on S2C header magic
        bridge.openBrowse(owner, ShopBrowser.FilterMode.ALL, ShopBrowser.SortMode.DEFAULT, "", 0);
        byte[] last = delegate.sentPackets.get(delegate.sentPackets.size() - 1);
        assertNotNull(last);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(last))) {
            byte[] magic = new byte[4];
            in.readFully(magic);
            assertEquals("FSS1", new String(magic, StandardCharsets.US_ASCII));
            assertEquals(1, in.readUnsignedByte());
        }
    }

    private static Player fakePlayer(UUID id, String name, boolean admin, boolean listening) {
        return fakePlayer(id, name, admin, listening, true);
    }

    private static Player fakePlayer(
            UUID id, String name, boolean admin, boolean listening, boolean hasUsePerm) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getName" -> name;
                                    case "isOnline" -> true;
                                    case "isDead" -> false;
                                    case "hasPermission" ->
                                            (hasUsePerm && "fugu.signshop.use".equals(args[0]))
                                                    || admin;
                                    case "getListeningPluginChannels" ->
                                            listening ? Set.of(SignShopWireCodec.S2C_CHANNEL) : Set.of();
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    case "toString" -> name;
                                    default -> null;
                                });
    }

    private static ItemStack fakeItem(Material material, boolean hasDisplayName) {
        ItemMeta meta =
                !hasDisplayName
                        ? null
                        : (ItemMeta)
                                Proxy.newProxyInstance(
                                        ItemMeta.class.getClassLoader(),
                                        new Class<?>[] {ItemMeta.class},
                                        (proxy, method, args) ->
                                                switch (method.getName()) {
                                                    case "hasDisplayName" -> true;
                                                    case "displayName" -> Component.text("特別剣");
                                                    case "getEnchants" -> java.util.Map.of();
                                                    case "hasEnchants" -> false;
                                                    case "getPersistentDataContainer" -> null;
                                                    case "equals" -> proxy == args[0];
                                                    case "hashCode" -> 42;
                                                    default -> null;
                                                });
        return new ItemStack() {
            @Override
            public Material getType() {
                return material;
            }

            @Override
            public int getAmount() {
                return 1;
            }

            @Override
            public void setAmount(int amount) {}

            @Override
            public boolean hasItemMeta() {
                return meta != null;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }

            @Override
            public byte[] serializeAsBytes() {
                return (material.name() + ":" + hasDisplayName).getBytes(StandardCharsets.UTF_8);
            }

            @Override
            public ItemStack clone() {
                return this;
            }
        };
    }

    private static final class RecordingDelegate implements SignShopCompanionBridge.ActionDelegate {
        int createCalls;
        int updateCalls;
        int deleteCalls;
        int tradeCalls;
        int lastTradeQty;
        final List<byte[]> sentPackets = new ArrayList<>();

        @Override
        public boolean createShop(Player player, ShopQuickCreateGui.SessionState state) {
            createCalls++;
            return true;
        }

        @Override
        public boolean updateShop(Player player, ShopQuickCreateGui.SessionState state) {
            updateCalls++;
            return true;
        }

        @Override
        public boolean deleteShop(Player player, UUID shopId) {
            deleteCalls++;
            return true;
        }

        @Override
        public void executeRemoteTrade(Player player, ShopRecord shop, int qty, Runnable onSettled) {
            tradeCalls++;
            lastTradeQty = qty;
            if (onSettled != null) {
                onSettled.run();
            }
        }

        @Override
        public void openClassicBrowser(
                Player player,
                ShopBrowser.FilterMode filter,
                ShopBrowser.SortMode sort,
                String query,
                int page) {}

        @Override
        public void openClassicCreateOrManage(Player player, ShopQuickCreateGui.SessionState draft) {}

        @Override
        public void sendLocateMessage(Player viewer, ShopRecord shop, int stock) {}

        @Override
        public void sendPacket(Player player, byte[] payload) {
            sentPackets.add(payload);
        }
    }
}
