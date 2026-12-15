package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

/** B-248 Wave 1: ticket consumption protection, SlotFx display contract, companion gates, RCON. */
class B248Wave1TicketProtectionCompanionTest {

    /** Server-free ItemStack double (no RegistryAccess needed), mirroring other module tests. */
    private static ItemStack fakeStack(
            Material type, int amount, Map<NamespacedKey, Object[]> pdcStore) {
        ItemMeta meta = pdcStore == null ? null : fakeMeta(pdcStore);
        return new ItemStack() {
            private int qty = amount;

            @Override
            public Material getType() {
                return type;
            }

            @Override
            public int getAmount() {
                return qty;
            }

            @Override
            public void setAmount(int next) {
                this.qty = next;
            }

            @Override
            public int getMaxStackSize() {
                return 64;
            }

            @Override
            public boolean hasItemMeta() {
                return meta != null;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }

            @Override
            public ItemStack clone() {
                return fakeStack(type, qty, pdcStore);
            }
        };
    }

    private static ItemMeta fakeMeta(Map<NamespacedKey, Object[]> store) {
        PersistentDataContainer pdc = fakePdc(store);
        return (ItemMeta) Proxy.newProxyInstance(
                B248Wave1TicketProtectionCompanionTest.class.getClassLoader(),
                new Class<?>[] {ItemMeta.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPersistentDataContainer" -> pdc;
                    case "hasDisplayName", "hasCustomName", "hasLore" -> false;
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object[]> store) {
        return (PersistentDataContainer) Proxy.newProxyInstance(
                B248Wave1TicketProtectionCompanionTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "get" -> {
                        Object[] entry = store.get(args[0]);
                        // Wrong stored type reads as absent (Paper semantics).
                        yield entry != null && entry[0] == args[1] ? entry[1] : null;
                    }
                    case "has" -> {
                        Object[] entry = store.get(args[0]);
                        yield entry != null && (args.length < 2 || entry[0] == args[1]);
                    }
                    case "getKeys" -> new HashSet<>(store.keySet());
                    case "set" -> {
                        store.put((NamespacedKey) args[0], new Object[] {args[1], args[2]});
                        yield null;
                    }
                    case "remove" -> {
                        store.remove(args[0]);
                        yield null;
                    }
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> rt) {
        if (rt == boolean.class) return false;
        if (rt == int.class) return 0;
        if (rt == long.class) return 0L;
        if (rt == double.class) return 0.0d;
        if (rt == float.class) return 0.0f;
        return null;
    }

    private static ItemStack fakeTicket(String rarityName, int amount) {
        Map<NamespacedKey, Object[]> store = new HashMap<>();
        store.put(GachaTicketPdc.RARITY_KEY, new Object[] {PersistentDataType.STRING, rarityName});
        store.put(GachaTicketItems.IDENTITY_KEY,
                new Object[] {PersistentDataType.STRING, "fugu:gacha_ticket_" + rarityName.toLowerCase()});
        return fakeStack(Material.PAPER, amount, store);
    }

    private static ItemStack malformedTicket() {
        Map<NamespacedKey, Object[]> store = new HashMap<>();
        store.put(GachaTicketPdc.RARITY_KEY, new Object[] {PersistentDataType.INTEGER, 7});
        return fakeStack(Material.PAPER, 1, store);
    }

    private static ItemStack plainPaper(int amount) {
        return fakeStack(Material.PAPER, amount, null);
    }

    private static ItemStack[] matrixOf(ItemStack stack, int slots) {
        ItemStack[] matrix = new ItemStack[9];
        for (int i = 0; i < slots; i++) {
            matrix[i] = stack;
        }
        return matrix;
    }

    @Test
    void corruptedPdcTicketIsCandidateButNeverReadableRarity() {
        ItemStack bad = malformedTicket();
        assertTrue(GachaTicketPdc.isTicketCandidate(bad));
        assertTrue(GachaTicketPdc.isMalformedTicket(bad));
        assertTrue(GachaTicketPdc.readRarityName(bad).isEmpty());
        ItemStack good = fakeTicket("COMMON", 1);
        assertTrue(GachaTicketPdc.isTicketCandidate(good));
        assertFalse(GachaTicketPdc.isMalformedTicket(good));
        assertEquals("COMMON", GachaTicketPdc.readRarityName(good).orElseThrow());
        assertFalse(GachaTicketPdc.isTicketCandidate(plainPaper(1)));
        assertFalse(GachaTicketPdc.isTicketCandidate(null));
    }

    @Test
    void workbenchMatrixGuardAllowsOnlyConfirmedUpgradeDowngrade() {
        ItemStack common9 = fakeTicket("COMMON", 9);
        assertFalse(GachaTicketProtection.shouldBlockWorkbenchMatrix(matrixOf(common9, 9)));
        ItemStack single = fakeTicket("UNCOMMON", 64);
        ItemStack[] downgrade = new ItemStack[9];
        downgrade[4] = single;
        assertFalse(GachaTicketProtection.shouldBlockWorkbenchMatrix(downgrade));
        // Plain paper is untouched.
        assertFalse(GachaTicketProtection.shouldBlockWorkbenchMatrix(
                matrixOf(plainPaper(9), 9)));
        // Malformed ticket candidate in matrix -> blocked (never a confirmed recipe).
        assertTrue(GachaTicketProtection.shouldBlockWorkbenchMatrix(matrixOf(malformedTicket(), 1)));
        // Mixed rarities -> blocked.
        ItemStack[] mixed = matrixOf(fakeTicket("COMMON", 1), 9);
        mixed[0] = fakeTicket("RARE", 1);
        assertTrue(GachaTicketProtection.shouldBlockWorkbenchMatrix(mixed));
        // Incomplete uniform set (5 of 9) -> blocked.
        assertTrue(GachaTicketProtection.shouldBlockWorkbenchMatrix(matrixOf(common9, 5)));
    }

    @Test
    void protectedStationsAndTransfers() {
        ItemStack ticket = fakeTicket("RARE", 1);
        ItemStack plain = plainPaper(1);
        for (String type : new String[] {
            "ANVIL", "CARTOGRAPHY", "GRINDSTONE", "LOOM", "SMITHING",
            "STONECUTTER", "MERCHANT", "FURNACE", "BLAST_FURNACE", "SMOKER", "CRAFTER"
        }) {
            assertTrue(GachaTicketProtection.isProtectedTopTypeName(type), type);
            assertTrue(
                    GachaTicketProtection.shouldBlockTopInventoryInteraction(type, ticket, null),
                    type);
            assertFalse(
                    GachaTicketProtection.shouldBlockTopInventoryInteraction(type, plain, null),
                    type);
        }
        assertFalse(GachaTicketProtection.shouldBlockTopInventoryInteraction(
                "PLAYER", ticket, null));
        assertFalse(GachaTicketProtection.shouldBlockTopInventoryInteraction(
                (String) null, ticket, null));
        assertTrue(GachaTicketProtection.shouldBlockMerchantTrade(ticket, null));
        assertTrue(GachaTicketProtection.shouldBlockMerchantTrade(null, malformedTicket()));
        assertFalse(GachaTicketProtection.shouldBlockMerchantTrade(plain, plain));
        assertTrue(GachaTicketProtection.shouldBlockFurnaceFuel(ticket));
        assertFalse(GachaTicketProtection.shouldBlockFurnaceFuel(plain));
        // Hopper/dropper/dispenser transport blocked on either side; player chest is fine.
        assertTrue(GachaTicketProtection.shouldBlockTransfer("CHEST", "HOPPER", ticket));
        assertTrue(GachaTicketProtection.shouldBlockTransfer("HOPPER", "CHEST", ticket));
        assertTrue(GachaTicketProtection.shouldBlockTransfer("CHEST", "FURNACE", ticket));
        assertTrue(GachaTicketProtection.shouldBlockTransfer("DROPPER", "CHEST", ticket));
        assertTrue(GachaTicketProtection.shouldBlockTransfer("CHEST", "DISPENSER", ticket));
        assertFalse(GachaTicketProtection.shouldBlockTransfer("CHEST", "PLAYER", ticket));
        assertFalse(GachaTicketProtection.shouldBlockTransfer("CHEST", "HOPPER", plain));
    }

    @Test
    void slotFxIsDisplayOnlyWithMarkerAndCleanup() throws Exception {
        assertEquals("fugu:slot_fx_display", SlotFx.displayMarkerKey().asString());
        assertEquals(45L, SlotFx.DISPLAY_TICKS);
        assertEquals(0, SlotFx.trackedDisplayCount());
        SlotFx.cleanupAll(); // no-op safe at startup
        SlotFx.cleanupChunk(null, 0, 0);
        assertEquals(0, SlotFx.trackedDisplayCount());

        Path source = Path.of("src/main/java/dev/fugu/gacha/SlotFx.java");
        if (Files.isRegularFile(source)) {
            String text = Files.readString(source);
            assertFalse(text.contains("dropItem("), "SlotFx must never spawn ground Items");
            assertFalse(text.contains("GachaTicketItems.create"), "rain must not mint real tickets");
            assertTrue(text.contains("ItemDisplay"));
            assertTrue(text.contains("cleanupChunk"));
            assertTrue(text.contains("cleanupAll"));
        }
    }

    @Test
    void levelBandsOddsLinesWordingAndDefaultFifty() {
        GachaLevelBands bands = new GachaLevelBands(90, 10, 2048);
        assertEquals(50, GachaLevelBands.DEFAULT_PITY_THRESHOLD);
        assertTrue(bands.oddsLines(50).stream().anyMatch(l -> l.contains("連続49回の次（50回目）")));
        assertTrue(bands.oddsLines(75).stream().anyMatch(l -> l.contains("連続74回の次（75回目）")));
        assertTrue(bands.oddsLines().stream().anyMatch(l -> l.contains("連続49回の次（50回目）")));
    }

    @Test
    void inventoryFitNeverNegative() {
        // Similar slot over-full (amount > max) contributes zero capacity, not negative.
        assertEquals(0, InventoryFit.computeOutputCapacity(
                1, i -> 70, i -> false, i -> true, 64));
        assertEquals(64, InventoryFit.computeOutputCapacity(
                1, i -> 0, i -> true, i -> false, 64));
    }

    @Test
    void companionScreenGenAndOriginGates() {
        assertTrue(GachaCompanionBridge.screenGenMatches(3, 0)); // legacy client passes
        assertTrue(GachaCompanionBridge.screenGenMatches(3, 3));
        assertFalse(GachaCompanionBridge.screenGenMatches(3, 2));
        assertFalse(GachaCompanionBridge.screenGenMatches(1, 3));

        String companionKey = "legacy:111";
        String otherKey = "legacy:222";
        // Legacy clients keep the direct path.
        assertTrue(GachaCompanionBridge.rerollOriginAllowed(false, "", "", otherKey));
        // New client: companion-origin or confirmed sessions only.
        assertTrue(GachaCompanionBridge.rerollOriginAllowed(true, companionKey, "", companionKey));
        assertTrue(GachaCompanionBridge.rerollOriginAllowed(true, "", companionKey, companionKey));
        assertFalse(GachaCompanionBridge.rerollOriginAllowed(true, "", "", companionKey));
        assertFalse(GachaCompanionBridge.rerollOriginAllowed(
                true, companionKey, otherKey, "legacy:999"));
        assertFalse(GachaCompanionBridge.rerollOriginAllowed(true, companionKey, companionKey, ""));
    }

    @Test
    void companionSnapshotTailSentinelAndRerollFullCost() throws Exception {
        var base = new GachaWireCodec.GachaSnapshot(
                false, 1, 0, 0, 2, 10000, 10000, 0, 50, 0, 5, 0,
                false, false, java.util.List.of(), "COMMON", "IDLE", "COMMON",
                false, false, false, java.util.List.of(), java.util.List.of(),
                false, 1, 2, 3, "");
        var full = base.withUpsidePityInclusive(true)
                .withDropPities(true, true, java.util.List.of(
                        new GachaWireCodec.DropPity("FISHING", 7, 50)))
                .withConnectionEpochScreenGen(2, 3)
                .withLastAck("req_12345678", "OK")
                .withActiveSession("legacy:999", 0)
                .withRerollFullCostMinor(0L);
        assertTrue(full.hasConsistentActiveSessionSentinel());
        var decoded = GachaWireCodec.decodeSnapshotS2C(GachaWireCodec.encodeSnapshotS2C(full));
        assertTrue(decoded.upsidePityInclusive());
        assertTrue(decoded.dropPitiesPresent());
        assertEquals(7, decoded.dropPities().get(0).missStreak());
        assertEquals(50, decoded.dropPities().get(0).threshold());
        assertEquals(2, decoded.connectionEpoch());
        assertEquals(3, decoded.screenGen());
        assertEquals("req_12345678", decoded.lastAckRequestId());
        assertEquals("OK", decoded.lastAckStatus());
        assertEquals(0L, decoded.rerollFullCostMinor()); // free FULL reroll

        var unavailable = base.withRerollFullCostMinor(-1L);
        assertEquals(-1L, GachaWireCodec.decodeSnapshotS2C(
                GachaWireCodec.encodeSnapshotS2C(unavailable)).rerollFullCostMinor());
        var paid = base.withRerollFullCostMinor(12345L);
        assertEquals(12345L, GachaWireCodec.decodeSnapshotS2C(
                GachaWireCodec.encodeSnapshotS2C(paid)).rerollFullCostMinor());
    }

    @Test
    void rconTargetAndSourceParsing() {
        UUID id = UUID.randomUUID();
        assertEquals(id, GachaCommand.resolveTargetUuid(id.toString()).orElseThrow());
        assertTrue(GachaCommand.resolveTargetUuid("definitely-not-a-player-zzz").isEmpty());
        assertTrue(GachaCommand.resolveTargetUuid("").isEmpty());
        assertEquals(GachaDropPitySource.CHEST, GachaCommand.parseSource("chest"));
        assertEquals(GachaDropPitySource.CRAZY_MOB, GachaCommand.parseSource("CRAZY_MOB"));
        assertEquals(null, GachaCommand.parseSource("NOPE"));
    }
}
