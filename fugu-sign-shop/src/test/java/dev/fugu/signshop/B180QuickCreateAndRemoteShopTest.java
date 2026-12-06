package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.ids.CurrencyId;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class B180QuickCreateAndRemoteShopTest {
    @TempDir Path temp;

    @Test
    void quickCreateSessionStatePricePresetsDeltasAndTogglesWorkCleanly() {
        ShopQuickCreateGui.SessionState st =
                new ShopQuickCreateGui.SessionState(
                        ShopQuickCreateGui.GuiMode.CREATE,
                        null,
                        "world",
                        10,
                        64,
                        10,
                        2,
                        new SimpleItemStack(Material.DIAMOND),
                        ShopMode.SELL,
                        PricingMode.ORACLE,
                        10_000L);
        assertEquals(ShopMode.SELL, st.shopMode);
        assertEquals(PricingMode.ORACLE, st.pricingMode);

        st.toggleShopMode();
        assertEquals(ShopMode.BUY, st.shopMode);

        // Applying delta from ORACLE switches to MANUAL starting from live oracle quote
        st.applyMajorDelta(50L, 12_000L); // 120 + 50 = 170 coins = 17,000 minor
        assertEquals(PricingMode.MANUAL, st.pricingMode);
        assertEquals(17_000L, st.manualPriceMinor);

        // Presets set exact minor amount
        st.setPresetMajor(500L);
        assertEquals(50_000L, st.manualPriceMinor);

        // Negative delta clamps safely above 0
        st.applyMajorDelta(-999_999L, 0L);
        assertTrue(st.manualPriceMinor >= 100L);

        // Toggle oracle ON and back OFF
        st.toggleOracle(25_000L);
        assertEquals(PricingMode.ORACLE, st.pricingMode);
        st.toggleOracle(25_000L);
        assertEquals(PricingMode.MANUAL, st.pricingMode);
        assertEquals(25_000L, st.manualPriceMinor);
    }

    @Test
    void quickCreateTriggerSkipsPlainAxeAndAirButAllowsNormalItems() {
        assertFalse(ShopListener.shouldTriggerQuickCreate(null));
        assertFalse(ShopListener.shouldTriggerQuickCreate(new SimpleItemStack(Material.AIR)));
        assertFalse(ShopListener.shouldTriggerQuickCreate(new SimpleItemStack(Material.IRON_AXE)));
        assertFalse(ShopListener.shouldTriggerQuickCreate(new SimpleItemStack(Material.DIAMOND_AXE)));
        assertTrue(ShopListener.shouldTriggerQuickCreate(new SimpleItemStack(Material.DIAMOND)));
        assertTrue(ShopListener.shouldTriggerQuickCreate(new SimpleItemStack(Material.EMERALD)));
        assertTrue(ShopListener.shouldTriggerQuickCreate(new SimpleItemStack(Material.DIAMOND_SWORD)));
    }

    @Test
    void shopRecordCachedStockIsUsedWhenUnloadedAndUpdatedInStore() {
        Logger logger = Logger.getLogger("CachedStockTest");
        ShopStore store = new ShopStore(temp.resolve("shops-cached.yml").toFile(), logger);
        UUID shopId = UUID.randomUUID();
        ShopRecord rec =
                new ShopRecord(
                        shopId,
                        UUID.randomUUID(),
                        "Alice",
                        "world",
                        100,
                        64,
                        100,
                        100,
                        64,
                        99,
                        new SimpleItemStack(Material.EMERALD),
                        10_000L,
                        ShopMode.SELL,
                        PricingMode.MANUAL,
                        null,
                        null,
                        false,
                        42);
        ShopVisuals.evictStockCache(shopId);
        assertEquals(42, rec.cachedStock());
        assertEquals(42, ShopVisuals.stockForSign(rec));

        store.indexForTest(rec);
        assertTrue(store.updateCachedStock(shopId, 17, false));
        ShopRecord updated = store.byId(shopId).orElseThrow();
        assertEquals(17, updated.cachedStock());
        assertEquals(17, ShopVisuals.stockForSign(updated));
    }

    @Test
    void browserGuiRemoteClicksRouteToTradeBulkManageAndCoords() {
        Logger logger = Logger.getLogger("BrowserRemoteClickTest");
        ShopStore store = new ShopStore(temp.resolve("shops-remote.yml").toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopSalesLedger ledger = new ShopSalesLedger(temp.resolve("sales-remote.yml").toFile(), logger);
        ShopBrowserGui gui = new ShopBrowserGui(store, pricing, ledger);

        UUID ownerId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        ShopRecord shop =
                new ShopRecord(
                        UUID.nameUUIDFromBytes("remote-1".getBytes(StandardCharsets.UTF_8)),
                        ownerId,
                        "Alice",
                        "world",
                        200,
                        64,
                        200,
                        200,
                        64,
                        199,
                        new SimpleItemStack(Material.EMERALD),
                        10_000L,
                        ShopMode.SELL,
                        PricingMode.MANUAL,
                        null,
                        null,
                        false,
                        20);

        AtomicInteger tradeCalls = new AtomicInteger();
        AtomicInteger lastQty = new AtomicInteger();
        AtomicInteger manageCalls = new AtomicInteger();
        AtomicLong now = new AtomicLong(10_000L);

        ShopBrowserGuiListener.RemoteActionPort port =
                new ShopBrowserGuiListener.RemoteActionPort() {
                    @Override
                    public ShopRecord latestShop(ShopRecord fallback) {
                        return shop;
                    }

                    @Override
                    public ShopPricing.Quote quoteFor(ShopRecord s) {
                        return pricing.quoteFor(s);
                    }

                    @Override
                    public String formatQuote(ShopPricing.Quote q) {
                        return pricing.format(q);
                    }

                    @Override
                    public void openManage(Player player, ShopRecord s) {
                        manageCalls.incrementAndGet();
                    }

                    @Override
                    public void executeRemoteTrade(
                            Player player, ShopRecord s, int qty, Runnable onSettled) {
                        tradeCalls.incrementAndGet();
                        lastQty.set(qty);
                    }
                };

        ShopBrowserGuiListener listener = new ShopBrowserGuiListener(null, gui, port, now::get);
        ShopBrowserGui.Holder holder =
                new ShopBrowserGui.Holder(
                        ShopBrowser.FilterMode.ALL, ShopBrowser.SortMode.DEFAULT, "", 0, 1);
        holder.slotShops.put(10, new ShopBrowser.Entry(shop, 20));
        Inventory top = fakeInventory(holder, 54);
        Inventory bottom = fakeInventory(null, 36);

        List<String> custMsgs = new ArrayList<>();
        Player customer = fakePlayer(customerId, "Bob", custMsgs, null);
        InventoryView custView = fakeView(customer, top, bottom);

        // Left-click -> remote trade qty=1
        InventoryClickEvent leftClick =
                new InventoryClickEvent(
                        custView, InventoryType.SlotType.CONTAINER, 10, ClickType.LEFT, InventoryAction.PICKUP_ALL);
        listener.onClick(leftClick);
        assertTrue(leftClick.isCancelled());
        assertEquals(1, tradeCalls.get());
        assertEquals(1, lastQty.get());

        // Shift+Left-click -> bulk remote trade qty=16
        InventoryClickEvent shiftLeft =
                new InventoryClickEvent(
                        custView, InventoryType.SlotType.CONTAINER, 10, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY);
        listener.onClick(shiftLeft);
        assertTrue(shiftLeft.isCancelled());
        assertEquals(2, tradeCalls.get());
        assertEquals(16, lastQty.get());

        // Right-click -> coordinates message only (no trade)
        InventoryClickEvent rightClick =
                new InventoryClickEvent(
                        custView, InventoryType.SlotType.CONTAINER, 10, ClickType.RIGHT, InventoryAction.PICKUP_HALF);
        listener.onClick(rightClick);
        assertTrue(rightClick.isCancelled());
        assertEquals(2, tradeCalls.get());
        assertFalse(custMsgs.isEmpty());

        // Bait-and-switch guard: price change, mode flip, or item swap must reject
        ShopRecord repriced = shop.withOffer(shop.template(), 999_000L, PricingMode.MANUAL);
        ShopRecord flipped = shop.withMode(ShopMode.BUY);
        ShopRecord swapped = shop.withOffer(new SimpleItemStack(Material.DIRT), 10_000L, PricingMode.MANUAL);
        ShopBrowser.Entry shownEntry = new ShopBrowser.Entry(shop, 20);
        assertTrue(ShopBrowserGuiListener.matchesDisplayedTerms(shownEntry, 10_000L, shop, pricing.quoteFor(shop)));
        assertFalse(ShopBrowserGuiListener.matchesDisplayedTerms(shownEntry, 10_000L, repriced, pricing.quoteFor(repriced)));
        assertFalse(ShopBrowserGuiListener.matchesDisplayedTerms(shownEntry, 10_000L, flipped, pricing.quoteFor(flipped)));
        assertFalse(ShopBrowserGuiListener.matchesDisplayedTerms(shownEntry, 10_000L, swapped, pricing.quoteFor(swapped)));

        // Owner left-click -> opens Manage GUI (no trade)
        Player owner = fakePlayer(ownerId, "Alice", new ArrayList<>(), null);
        InventoryView ownerView = fakeView(owner, top, bottom);
        InventoryClickEvent ownerClick =
                new InventoryClickEvent(
                        ownerView, InventoryType.SlotType.CONTAINER, 10, ClickType.LEFT, InventoryAction.PICKUP_ALL);
        listener.onClick(ownerClick);
        assertTrue(ownerClick.isCancelled());
        assertEquals(1, manageCalls.get());
        assertEquals(2, tradeCalls.get());
    }

    @Test
    void reserveMultiUnitPullsExactCountRollsBackOnShortageAndAllowsRemoteMailOverflow() {
        Logger logger = Logger.getLogger("MultiUnitReserveTest");
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopPurchaseService svc =
                new ShopPurchaseService(
                        null,
                        null,
                        new CurrencyId("fugu_coin"),
                        0L,
                        pricing,
                        2,
                        50,
                        UUID.fromString(ShopTax.DEFAULT_TREASURY_UUID),
                        logger,
                        Runnable::run);

        ItemStack template = new SimpleItemStack(Material.EMERALD);
        ItemStack[] chestSlots = new ItemStack[27];
        chestSlots[0] = new SimpleItemStack(Material.EMERALD, 5);
        Inventory chestInv = mutableInventory(chestSlots);

        // Full player inventory (all 36 slots occupied with stone)
        ItemStack[] fullSlots = new ItemStack[36];
        for (int i = 0; i < fullSlots.length; i++) {
            fullSlots[i] = new SimpleItemStack(Material.STONE, 64);
        }
        PlayerInventory fullInv = mutablePlayerInventory(fullSlots);
        List<String> msgs = new ArrayList<>();
        Player buyer = fakePlayer(UUID.randomUUID(), "FullBuyer", msgs, fullInv);

        // Local trade (allowMailOverflow=false) rejects full inventory and restores chest stock
        ShopPurchaseService.Reserved localFail =
                svc.reserveFromInventories(buyer, chestInv, template, true, 3, false);
        assertNull(localFail);
        assertEquals(5, ChestStock.countSimilar(chestInv, template));

        // Remote trade (allowMailOverflow=true) succeeds even with full inventory and pulls exactly 3
        ShopPurchaseService.Reserved remoteOk =
                svc.reserveFromInventories(buyer, chestInv, template, true, 3, true);
        assertNotNull(remoteOk);
        assertEquals(3, remoteOk.quantity());
        assertEquals(2, ChestStock.countSimilar(chestInv, template));

        // Requesting 5 when only 2 remain fails atomically and restores all 2 back to chest
        ShopPurchaseService.Reserved shortFail =
                svc.reserveFromInventories(buyer, chestInv, template, true, 5, true);
        assertNull(shortFail);
        assertEquals(2, ChestStock.countSimilar(chestInv, template));
    }

    private static Inventory fakeInventory(InventoryHolder holder, int size) {
        return (Inventory)
                Proxy.newProxyInstance(
                        Inventory.class.getClassLoader(),
                        new Class<?>[] {Inventory.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getHolder" -> holder;
                                    case "getSize" -> size;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> defaultRet(method.getReturnType());
                                });
    }

    private static Inventory mutableInventory(ItemStack[] slots) {
        return (Inventory)
                Proxy.newProxyInstance(
                        Inventory.class.getClassLoader(),
                        new Class<?>[] {Inventory.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getContents", "getStorageContents" -> slots;
                                    case "getSize" -> slots.length;
                                    case "setItem" -> {
                                        slots[(int) args[0]] = (ItemStack) args[1];
                                        yield null;
                                    }
                                    case "addItem" -> {
                                        ItemStack[] toAdd = (ItemStack[]) args[0];
                                        for (ItemStack item : toAdd) {
                                            addToSlots(slots, item);
                                        }
                                        yield new java.util.HashMap<Integer, ItemStack>();
                                    }
                                    default -> defaultRet(method.getReturnType());
                                });
    }

    private static PlayerInventory mutablePlayerInventory(ItemStack[] slots) {
        return (PlayerInventory)
                Proxy.newProxyInstance(
                        PlayerInventory.class.getClassLoader(),
                        new Class<?>[] {PlayerInventory.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getContents", "getStorageContents" -> slots;
                                    case "getSize" -> slots.length;
                                    case "setItem" -> {
                                        slots[(int) args[0]] = (ItemStack) args[1];
                                        yield null;
                                    }
                                    default -> defaultRet(method.getReturnType());
                                });
    }

    private static void addToSlots(ItemStack[] slots, ItemStack item) {
        if (item == null) return;
        int rem = item.getAmount();
        for (int i = 0; i < slots.length && rem > 0; i++) {
            if (slots[i] != null && slots[i].isSimilar(item) && slots[i].getAmount() < slots[i].getMaxStackSize()) {
                int add = Math.min(rem, slots[i].getMaxStackSize() - slots[i].getAmount());
                slots[i].setAmount(slots[i].getAmount() + add);
                rem -= add;
            }
        }
        for (int i = 0; i < slots.length && rem > 0; i++) {
            if (slots[i] == null) {
                int add = Math.min(rem, item.getMaxStackSize());
                ItemStack c = item.clone();
                c.setAmount(add);
                slots[i] = c;
                rem -= add;
            }
        }
    }

    private static Player fakePlayer(
            UUID id, String name, List<String> messages, PlayerInventory inv) {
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
                                    case "getInventory" -> inv;
                                    case "getLocation" -> null;
                                    case "getOpenInventory" -> null;
                                    case "sendMessage" -> {
                                        if (args != null && args.length > 0 && args[0] != null) {
                                            messages.add(args[0].toString());
                                        }
                                        yield null;
                                    }
                                    default -> defaultRet(method.getReturnType());
                                });
    }

    private static InventoryView fakeView(Player player, Inventory top, Inventory bottom) {
        return (InventoryView)
                Proxy.newProxyInstance(
                        InventoryView.class.getClassLoader(),
                        new Class<?>[] {InventoryView.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPlayer" -> player;
                                    case "getTopInventory" -> top;
                                    case "getBottomInventory" -> bottom;
                                    case "getInventory" -> {
                                        int raw = (int) args[0];
                                        yield raw < top.getSize() ? top : bottom;
                                    }
                                    case "convertSlot" -> {
                                        int raw = (int) args[0];
                                        yield raw < top.getSize() ? raw : raw - top.getSize();
                                    }
                                    case "getType" -> InventoryType.CHEST;
                                    default -> defaultRet(method.getReturnType());
                                });
    }

    private static Object defaultRet(Class<?> ret) {
        if (ret == boolean.class) return false;
        if (ret == int.class) return 0;
        if (ret == long.class) return 0L;
        if (ret == double.class) return 0.0;
        return null;
    }

    private static final class SimpleItemStack extends ItemStack {
        private final Material mat;
        private int amt;

        SimpleItemStack(Material mat) {
            this(mat, 1);
        }

        SimpleItemStack(Material mat, int amt) {
            this.mat = mat;
            this.amt = amt;
        }

        @Override
        public Material getType() {
            return mat;
        }

        @Override
        public int getAmount() {
            return amt;
        }

        @Override
        public void setAmount(int amount) {
            this.amt = amount;
        }

        @Override
        public int getMaxStackSize() {
            return 64;
        }

        @Override
        public boolean hasItemMeta() {
            return false;
        }

        @Override
        public org.bukkit.inventory.meta.ItemMeta getItemMeta() {
            return null;
        }

        @Override
        public boolean isSimilar(ItemStack other) {
            return other != null && other.getType() == mat;
        }

        @Override
        public ItemStack clone() {
            return new SimpleItemStack(mat, amt);
        }
    }
}
