package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.state.OperationStatus;
import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-309 Lane A: purchase reopening without ground drops. This harnessless module has no {@code
 * ItemStack.serializeAsBytes} registry, so deliveries/claims run against real SQLite journal
 * rows with dynamic {@code Player}/{@code PlayerInventory} proxies, a registry-free fake item
 * stack, and the service's snapshot-codec / save-hook seams. Covered: default reopen vs
 * emergency stop, saved immediate delivery ordering (add before save, never a drop), overflow
 * held for {@code /shop claim}, barter material claim states (unreconciled PREPARED held, settled
 * PREPARED / coin-confirmed REFUND_PENDING completed, coin-unconfirmed REFUND_PENDING kept for
 * coin reconciliation), Core {@code lookupSinkChargeAsync} reconciliation outcomes with
 * idempotent fixed-key refund resend, and all four OP resolve actions.
 */
final class B309VillagerPurchaseReopenAndClaimTest {

    @TempDir Path tempDir;

    private Path dbPath() {
        return tempDir.resolve("purchase-orders.db");
    }

    private static VillagerPurchaseJournal initializeAt(Path db) throws Exception {
        Path approval = VillagerPurchaseJournal.initApprovalFileFor(db);
        if (approval.getParent() != null) {
            Files.createDirectories(approval.getParent());
        }
        Files.writeString(
                approval,
                VillagerPurchaseJournal.formatInitApproval(db, UUID.randomUUID().toString()),
                StandardCharsets.UTF_8);
        return VillagerPurchaseJournal.initializeNew(db, approval);
    }

    /** Registry-free item double: type + amount only, with independent clones (like B-158). */
    private static final class FakeItemStack extends ItemStack {
        private final Material type;
        private int amount;

        FakeItemStack(Material type, int amount) {
            this.type = type;
            this.amount = amount;
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public boolean isEmpty() {
            return amount <= 0;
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
        public boolean isSimilar(ItemStack other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof FakeItemStack otherFake)) {
                return false;
            }
            return type == otherFake.type;
        }

        @Override
        public ItemStack clone() {
            return new FakeItemStack(type, amount);
        }

        @Override
        public String toString() {
            return type.name() + "x" + amount;
        }
    }

    /** Registry-free snapshot tokens ({@code TYPE:amount;...}) through the codec seam. */
    private static String encodeStacks(List<ItemStack> stacks) {
        if (stacks == null || stacks.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (ItemStack stack : stacks) {
            if (!out.isEmpty()) {
                out.append(';');
            }
            out.append(stack.getType().name()).append(':').append(stack.getAmount());
        }
        return out.toString();
    }

    private static List<ItemStack> decodeStacks(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            return List.of();
        }
        List<ItemStack> out = new ArrayList<>();
        for (String token : encoded.split(";")) {
            int colon = token.indexOf(':');
            out.add(
                    new FakeItemStack(
                            Material.valueOf(token.substring(0, colon)),
                            Integer.parseInt(token.substring(colon + 1))));
        }
        return out;
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }

    /** Dynamic Player/PlayerInventory/World proxies recording adds, saves, sends, and drops. */
    private static final class PlayerHarness {
        final UUID uuid;
        boolean online = true;
        final ItemStack[] slots;
        final List<String> events = new ArrayList<>();
        final List<Object> sent = new ArrayList<>();
        int dropCount;
        int saverCalls;
        int directSaveCalls;
        boolean saverThrows;
        final World world;
        final PlayerInventory inventory;
        final Player player;

        PlayerHarness(UUID uuid, int slotCount) {
            this.uuid = uuid;
            this.slots = new ItemStack[slotCount];
            this.world = createWorld();
            this.inventory = createInventory();
            this.player = createPlayer();
        }

        int totalOf(Material material) {
            int total = 0;
            for (ItemStack slot : slots) {
                if (slot != null && slot.getType() == material) {
                    total += slot.getAmount();
                }
            }
            return total;
        }

        private World createWorld() {
            InvocationHandler handler =
                    (proxy, method, args) -> {
                        String name = method.getName();
                        if ("dropItemNaturally".equals(name) || "dropItem".equals(name)) {
                            dropCount++;
                            events.add("drop");
                            return null;
                        }
                        if ("toString".equals(name)) {
                            return "harness-world";
                        }
                        if ("hashCode".equals(name)) {
                            return System.identityHashCode(proxy);
                        }
                        if ("equals".equals(name)) {
                            return proxy == (args == null ? null : args[0]);
                        }
                        return defaultValue(method.getReturnType());
                    };
            return (World)
                    Proxy.newProxyInstance(
                            World.class.getClassLoader(), new Class<?>[] {World.class}, handler);
        }

        private PlayerInventory createInventory() {
            InvocationHandler handler =
                    (proxy, method, args) -> {
                        String name = method.getName();
                        if ("getStorageContents".equals(name) || "getContents".equals(name)) {
                            return slots.clone();
                        }
                        if ("setStorageContents".equals(name)) {
                            ItemStack[] contents = (ItemStack[]) args[0];
                            Arrays.fill(slots, null);
                            if (contents != null) {
                                System.arraycopy(
                                        contents, 0, slots, 0, Math.min(contents.length, slots.length));
                            }
                            return null;
                        }
                        if ("getItem".equals(name)) {
                            return slots[(int) args[0]];
                        }
                        if ("setItem".equals(name)) {
                            slots[(int) args[0]] = (ItemStack) args[1];
                            return null;
                        }
                        if ("getSize".equals(name)) {
                            return slots.length;
                        }
                        if ("addItem".equals(name)) {
                            ItemStack[] items = (ItemStack[]) args[0];
                            Map<Integer, ItemStack> leftover = new LinkedHashMap<>();
                            for (ItemStack item : items) {
                                events.add("add:" + item.getType().name());
                                int remaining = item.getAmount();
                                for (int i = 0; i < slots.length && remaining > 0; i++) {
                                    ItemStack slot = slots[i];
                                    if (slot != null && slot.isSimilar(item)) {
                                        int add = Math.min(64 - slot.getAmount(), remaining);
                                        if (add > 0) {
                                            slot.setAmount(slot.getAmount() + add);
                                            remaining -= add;
                                        }
                                    }
                                }
                                for (int i = 0; i < slots.length && remaining > 0; i++) {
                                    if (slots[i] == null || slots[i].isEmpty()) {
                                        int placed = Math.min(64, remaining);
                                        ItemStack stack = item.clone();
                                        stack.setAmount(placed);
                                        slots[i] = stack;
                                        remaining -= placed;
                                    }
                                }
                                if (remaining > 0) {
                                    ItemStack left = item.clone();
                                    left.setAmount(remaining);
                                    leftover.put(0, left);
                                }
                            }
                            return leftover;
                        }
                        if ("toString".equals(name)) {
                            return "harness-inventory";
                        }
                        if ("hashCode".equals(name)) {
                            return System.identityHashCode(proxy);
                        }
                        if ("equals".equals(name)) {
                            return proxy == (args == null ? null : args[0]);
                        }
                        return defaultValue(method.getReturnType());
                    };
            return (PlayerInventory)
                    Proxy.newProxyInstance(
                            PlayerInventory.class.getClassLoader(),
                            new Class<?>[] {PlayerInventory.class},
                            handler);
        }

        private Player createPlayer() {
            InvocationHandler handler =
                    (proxy, method, args) -> {
                        String name = method.getName();
                        if ("getUniqueId".equals(name)) {
                            return uuid;
                        }
                        if ("isOnline".equals(name)) {
                            return online;
                        }
                        if ("getInventory".equals(name)) {
                            return inventory;
                        }
                        if ("getWorld".equals(name)) {
                            return world;
                        }
                        if ("getLocation".equals(name)) {
                            return new Location(world, 0, 0, 0);
                        }
                        if ("sendMessage".equals(name)) {
                            sent.add(args == null || args.length == 0 ? null : args[0]);
                            return null;
                        }
                        if ("saveData".equals(name)) {
                            directSaveCalls++;
                            events.add("saveData");
                            return null;
                        }
                        if ("getName".equals(name)) {
                            return "harness-player";
                        }
                        if ("toString".equals(name)) {
                            return "harness-player";
                        }
                        if ("hashCode".equals(name)) {
                            return System.identityHashCode(proxy);
                        }
                        if ("equals".equals(name)) {
                            return proxy == (args == null ? null : args[0]);
                        }
                        return defaultValue(method.getReturnType());
                    };
            return (Player)
                    Proxy.newProxyInstance(
                            Player.class.getClassLoader(), new Class<?>[] {Player.class}, handler);
        }
    }

    /** Service (open gate) wired with the recording save hook and registry-free codec. */
    private static VillagerPurchaseService serviceWithSeams(
            VillagerPurchaseJournal journal, PlayerHarness harness) {
        VillagerPurchaseService service = new VillagerPurchaseService(journal, false);
        service.setSnapshotCodecForTest(
                stacks -> encodeStacks(stacks), encoded -> decodeStacks(encoded));
        service.setPlayerDataSaverForTest(
                player -> {
                    harness.saverCalls++;
                    harness.events.add("save");
                    if (harness.saverThrows) {
                        throw new IllegalStateException("save boom");
                    }
                });
        // Direct main-thread hop by default (tests override it to simulate scheduling failure).
        service.setMainThreadSchedulerForTest(task -> task.run());
        return service;
    }

    private static VillagerPurchaseJournal.OrderRecord fixedPrepared(
            String orderId, UUID player, long priceMinor, String chargeKey) {
        return new VillagerPurchaseJournal.OrderRecord(
                orderId,
                player.toString(),
                "fixed",
                "trader-a:item-1",
                priceMinor,
                chargeKey,
                chargeKey + "-refund-0",
                null,
                VillagerPurchaseJournal.State.PREPARED,
                "",
                1_000L,
                1_000L,
                null,
                "",
                VillagerPurchaseJournal.MaterialReturnState.NONE);
    }

    private static VillagerPurchaseJournal.OrderRecord barterPrepared(
            String orderId, UUID player, long priceMinor, String chargeKey, String snapshot) {
        return new VillagerPurchaseJournal.OrderRecord(
                orderId,
                player.toString(),
                "barter",
                "villager:v1:0",
                priceMinor,
                chargeKey,
                chargeKey + "-refund-0",
                null,
                VillagerPurchaseJournal.State.PREPARED,
                "",
                1_000L,
                1_000L,
                null,
                snapshot,
                VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_PENDING);
    }

    private static void createChargeConfirmedFixed(
            VillagerPurchaseJournal journal,
            String orderId,
            UUID player,
            long priceMinor,
            String chargeKey) {
        journal.createPrepared(fixedPrepared(orderId, player, priceMinor, chargeKey));
        assertTrue(journal.markChargeConfirmed(orderId, "charge_confirmed", 1_100L));
    }

    private static CurrencyService.PostingResult okCommitted() {
        return CurrencyService.PostingResult.ok(
                new OperationId("op-" + UUID.randomUUID()), OperationStatus.COMMITTED, false);
    }

    @SuppressWarnings("unchecked")
    private static Set<String> inMemoryDeliveredOf(VillagerPurchaseService service)
            throws Exception {
        java.lang.reflect.Field field =
                VillagerPurchaseService.class.getDeclaredField(
                        "inMemoryDeliveredUnrecordedOrders");
        field.setAccessible(true);
        return (Set<String>) field.get(service);
    }

    @SuppressWarnings("unchecked")
    private static Set<String> inMemoryClaimedOf(VillagerPurchaseService service)
            throws Exception {
        java.lang.reflect.Field field =
                VillagerPurchaseService.class.getDeclaredField("inMemoryClaimedUnrecordedOrders");
        field.setAccessible(true);
        return (Set<String>) field.get(service);
    }

    @Test
    void configDefaultsToReopenedAndInstanceGateFollowsTestOnlyStop() throws Exception {
        try (InputStream in =
                B309VillagerPurchaseReopenAndClaimTest.class
                        .getClassLoader()
                        .getResourceAsStream("config.yml")) {
            Assumptions.assumeTrue(in != null, "module config.yml must be on the test classpath");
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            Assumptions.assumeTrue(
                    content.contains("currency-id"), "unexpected config.yml resource");
            assertTrue(
                    content.contains("purchases-enabled: true"),
                    "config.yml must default purchases-enabled to true (reopened)");
        }
        assertFalse(
                VillagerPurchaseService.isPurchaseAcceptanceStopped(),
                "B-309 static default gate is reopened");
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        assertFalse(
                new VillagerPurchaseService(journal, false).isAcceptanceStopped(),
                "default instance gate is open");
        assertTrue(
                new VillagerPurchaseService(journal, true).isAcceptanceStopped(),
                "purchases-enabled: false equivalent stays stopped");
        journal.close();
    }

    @Test
    void immediateDeliveryAddsThenSavesAndNeverDrops() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        PlayerHarness harness = new PlayerHarness(playerUuid, 2);
        createChargeConfirmedFixed(journal, "order-imm-1", playerUuid, 500L, "charge-imm-1");
        VillagerPurchaseService service = serviceWithSeams(journal, harness);

        VillagerPurchaseService.ImmediateDeliveryOutcome outcome =
                service.attemptImmediateDeliveryOrHold(
                        harness.player,
                        "order-imm-1",
                        List.of(new FakeItemStack(Material.DIAMOND, 3)));

        assertEquals(VillagerPurchaseService.ImmediateDeliveryOutcome.DELIVERED_SAVED, outcome);
        assertEquals(
                List.of("add:DIAMOND", "save"),
                harness.events,
                "full add must complete before the save hook runs");
        assertEquals(1, harness.saverCalls);
        assertEquals(3, harness.totalOf(Material.DIAMOND));
        assertEquals(0, harness.dropCount, "ground drop must never happen");
        VillagerPurchaseJournal.OrderRecord record =
                journal.findById("order-imm-1").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.CHARGE_CONFIRMED, record.state());
        assertFalse(record.hasDeliveryClaimPending());
        journal.close();
    }

    @Test
    void immediateDeliverySaverFailureKeepsDeliveredPendingWithoutRollback() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        PlayerHarness harness = new PlayerHarness(playerUuid, 2);
        harness.saverThrows = true;
        createChargeConfirmedFixed(journal, "order-imm-2", playerUuid, 500L, "charge-imm-2");
        VillagerPurchaseService service = serviceWithSeams(journal, harness);

        VillagerPurchaseService.ImmediateDeliveryOutcome outcome =
                service.attemptImmediateDeliveryOrHold(
                        harness.player,
                        "order-imm-2",
                        List.of(new FakeItemStack(Material.DIAMOND, 3)));

        assertEquals(
                VillagerPurchaseService.ImmediateDeliveryOutcome.DELIVERED_PENDING, outcome);
        assertEquals(1, harness.saverCalls);
        assertEquals(3, harness.totalOf(Material.DIAMOND), "in-memory grant is not rolled back");
        assertEquals(0, harness.dropCount);
        VillagerPurchaseJournal.OrderRecord record =
                journal.findById("order-imm-2").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.CHARGE_CONFIRMED, record.state());
        assertNotNull(record.deliveredAtMsOrNull(), "delivered-pending stamp must be recorded");
        assertTrue(record.isDeliveredPending());
        assertTrue(
                inMemoryDeliveredOf(service).contains("order-imm-2"),
                "in-memory grant stays marked until COMPLETED is durable");

        // Reconciliation converges the record for the in-memory grant instead of refunding.
        List<String> refundCalls = new ArrayList<>();
        service.setRefundPostingFunctionForTest(
                (playerId, amount, refundKey, reason) -> {
                    refundCalls.add(refundKey);
                    return CompletableFuture.completedFuture(okCommitted());
                });
        VillagerPurchaseService.ReconcileSummary summary =
                service.reconcilePendingOrdersAsync(null).join();
        assertEquals(1, summary.resolved());
        assertEquals(0, summary.errors(), "summary=" + summary);
        assertTrue(refundCalls.isEmpty(), "in-memory delivered order must never be refunded");
        assertEquals(
                VillagerPurchaseJournal.State.COMPLETED,
                journal.findById("order-imm-2").orElseThrow().state());
        assertFalse(
                inMemoryDeliveredOf(service).contains("order-imm-2"),
                "marker retires once COMPLETED is durable");
        journal.close();
    }

    @Test
    void overflowHoldsForClaimAndClaimCompletesAfterSpaceFrees() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        PlayerHarness harness = new PlayerHarness(playerUuid, 2);
        harness.slots[0] = new FakeItemStack(Material.DIAMOND, 64);
        harness.slots[1] = new FakeItemStack(Material.DIAMOND, 64);
        createChargeConfirmedFixed(journal, "order-hold-1", playerUuid, 500L, "charge-hold-1");
        VillagerPurchaseService service = serviceWithSeams(journal, harness);

        VillagerPurchaseService.ImmediateDeliveryOutcome outcome =
                service.attemptImmediateDeliveryOrHold(
                        harness.player,
                        "order-hold-1",
                        List.of(new FakeItemStack(Material.STONE, 2)));

        assertEquals(VillagerPurchaseService.ImmediateDeliveryOutcome.HELD_FOR_CLAIM, outcome);
        assertEquals(0, harness.totalOf(Material.STONE), "nothing granted into the full inventory");
        assertEquals(128, harness.totalOf(Material.DIAMOND));
        assertEquals(0, harness.saverCalls);
        assertEquals(0, harness.dropCount, "overflow must be held, never dropped");
        VillagerPurchaseJournal.OrderRecord held = journal.findById("order-hold-1").orElseThrow();
        assertTrue(held.hasDeliveryClaimPending());
        assertEquals("STONE:2", held.consumedMaterialsSnapshot());
        assertEquals(
                VillagerPurchaseJournal.DELIVERY_HELD_FOR_CLAIM_REASON, held.reason());
        // Journal hold is idempotent for the identical snapshot and refuses a different one.
        assertTrue(
                journal.holdDeliveryForClaim(
                        "order-hold-1",
                        "STONE:2",
                        VillagerPurchaseJournal.DELIVERY_HELD_FOR_CLAIM_REASON,
                        1_300L));
        assertFalse(
                journal.holdDeliveryForClaim(
                        "order-hold-1",
                        "STONE:9",
                        VillagerPurchaseJournal.DELIVERY_HELD_FOR_CLAIM_REASON,
                        1_400L));

        // Still full: claim refuses without granting or saving.
        VillagerPurchaseService.ClaimSummary refused =
                service.claimPendingForPlayer(harness.player);
        assertEquals(0, refused.claimedOrders());
        assertEquals(1, refused.remainingClaimable());
        assertEquals(0, refused.remainingReconciling());
        assertEquals(0, harness.saverCalls);
        assertEquals(0, harness.totalOf(Material.STONE));
        assertTrue(journal.findById("order-hold-1").orElseThrow().hasDeliveryClaimPending());

        // Free a slot: claim grants the full snapshot, saves, then completes durably.
        harness.slots[0] = null;
        harness.events.clear();
        VillagerPurchaseService.ClaimSummary claimed =
                service.claimPendingForPlayer(harness.player);
        assertEquals(1, claimed.claimedOrders());
        assertEquals(1, claimed.claimedStacks());
        assertEquals(0, claimed.remainingClaimable());
        assertEquals(0, claimed.remainingReconciling());
        assertEquals(List.of("add:STONE", "save"), harness.events);
        assertEquals(1, harness.saverCalls);
        assertEquals(2, harness.totalOf(Material.STONE));
        assertEquals(0, harness.dropCount);
        VillagerPurchaseJournal.OrderRecord done = journal.findById("order-hold-1").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.COMPLETED, done.state());
        assertFalse(service.hasPendingPurchase(playerUuid), "claim releases the purchase block");

        VillagerPurchaseService.ClaimSummary again = service.claimPendingForPlayer(harness.player);
        assertEquals(0, again.claimedOrders());
        assertEquals(1, harness.saverCalls, "a second claim must not grant or save again");
        journal.close();
    }

    @Test
    void unreconciledPreparedBarterMaterialsAreNotClaimableUntilChargeSideSettles()
            throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        PlayerHarness harness = new PlayerHarness(playerUuid, 4);
        String token = encodeStacks(List.of(new FakeItemStack(Material.IRON_INGOT, 5)));
        journal.createPrepared(
                barterPrepared("order-barter-unsettled", playerUuid, 300L, "charge-bs-1", token));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "order-barter-unsettled",
                        token,
                        "materials_acquired_pending_return",
                        1_100L));
        VillagerPurchaseService service = serviceWithSeams(journal, harness);

        // Charge side not yet reconciled (acquired reason): claim must not return materials.
        VillagerPurchaseService.ClaimSummary refused =
                service.claimPendingForPlayer(harness.player);
        assertEquals(0, refused.claimedOrders());
        assertEquals(0, refused.remainingClaimable());
        assertEquals(1, refused.remainingReconciling());
        assertEquals(0, harness.totalOf(Material.IRON_INGOT));
        assertEquals(0, harness.saverCalls);

        // Once settled into the fixed unconfirmed hold, the owner may claim exactly once.
        assertTrue(
                journal.beginMaterialReturn(
                        "order-barter-unsettled",
                        VillagerPurchaseService.MATERIAL_RETURN_UNCONFIRMED_REASON,
                        1_200L));
        VillagerPurchaseService.ClaimSummary claimed =
                service.claimPendingForPlayer(harness.player);
        assertEquals(1, claimed.claimedOrders());
        assertEquals(1, claimed.claimedStacks());
        assertEquals(5, harness.totalOf(Material.IRON_INGOT));
        assertEquals(1, harness.saverCalls);
        assertEquals(0, harness.dropCount);
        VillagerPurchaseJournal.OrderRecord done =
                journal.findById("order-barter-unsettled").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.REJECTED, done.state());
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.NONE, done.materialReturnState());
        assertEquals(token, done.consumedMaterialsSnapshot(), "snapshot stays as audit evidence");
        assertFalse(service.hasPendingPurchase(playerUuid));
        journal.close();
    }

    @Test
    void refundPendingBarterClaimCompletesOnlyAfterCoinSideIsConfirmed() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        String token = encodeStacks(List.of(new FakeItemStack(Material.IRON_INGOT, 5)));

        // Coin-confirmed REFUND_PENDING: claim finishes the order as REFUNDED.
        journal.createPrepared(
                barterPrepared("order-barter-confirmed", playerUuid, 300L, "charge-bc-1", token));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "order-barter-confirmed", token, "materials_acquired_pending_return", 1_100L));
        assertTrue(journal.markChargeConfirmed("order-barter-confirmed", "charge_confirmed", 1_200L));
        assertTrue(
                journal.transitionToRefundPending(
                        "order-barter-confirmed",
                        "charge-bc-1-refund-0",
                        300L,
                        "villager_barter_refund",
                        1_300L));
        assertTrue(
                journal.markCoinRefundConfirmed(
                        "order-barter-confirmed", playerUuid.toString(), "charge-bc-1-refund-0", 300L, 1_400L));
        assertTrue(
                journal.beginMaterialReturn(
                        "order-barter-confirmed",
                        VillagerPurchaseService.MATERIAL_RETURN_UNCONFIRMED_REASON,
                        1_500L));

        // Coin-unconfirmed REFUND_PENDING: materials claim, coin side stays reconciling.
        UUID otherUuid = UUID.randomUUID();
        journal.createPrepared(
                barterPrepared("order-barter-unconfirmed", otherUuid, 300L, "charge-bu-1", token));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "order-barter-unconfirmed",
                        token,
                        "materials_acquired_pending_return",
                        1_100L));
        assertTrue(journal.markChargeConfirmed("order-barter-unconfirmed", "charge_confirmed", 1_200L));
        assertTrue(
                journal.transitionToRefundPending(
                        "order-barter-unconfirmed",
                        "charge-bu-1-refund-0",
                        300L,
                        "villager_barter_refund",
                        1_300L));
        assertTrue(
                journal.beginMaterialReturn(
                        "order-barter-unconfirmed",
                        VillagerPurchaseService.MATERIAL_RETURN_UNCONFIRMED_REASON,
                        1_500L));

        PlayerHarness confirmedHarness = new PlayerHarness(playerUuid, 4);
        VillagerPurchaseService service = serviceWithSeams(journal, confirmedHarness);
        VillagerPurchaseService.ClaimSummary confirmedClaim =
                service.claimPendingForPlayer(confirmedHarness.player);
        assertEquals(1, confirmedClaim.claimedOrders());
        VillagerPurchaseJournal.OrderRecord confirmedDone =
                journal.findById("order-barter-confirmed").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.REFUNDED, confirmedDone.state());
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.NONE,
                confirmedDone.materialReturnState());
        assertEquals(5, confirmedHarness.totalOf(Material.IRON_INGOT));

        PlayerHarness otherHarness = new PlayerHarness(otherUuid, 4);
        VillagerPurchaseService otherService = serviceWithSeams(journal, otherHarness);
        VillagerPurchaseService.ClaimSummary unconfirmedClaim =
                otherService.claimPendingForPlayer(otherHarness.player);
        assertEquals(1, unconfirmedClaim.claimedOrders());
        assertEquals(0, unconfirmedClaim.remainingClaimable());
        assertEquals(1, unconfirmedClaim.remainingReconciling());
        VillagerPurchaseJournal.OrderRecord stillPending =
                journal.findById("order-barter-unconfirmed").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.REFUND_PENDING, stillPending.state());
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.NONE,
                stillPending.materialReturnState());
        assertFalse(stillPending.isCoinRefundConfirmed());
        assertEquals(5, otherHarness.totalOf(Material.IRON_INGOT));
        assertEquals(0, otherHarness.dropCount);
        journal.close();
    }

    @Test
    void reconcileCoreLookupSettlesNotFoundFoundCommittedAndPayloadMismatch() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        UUID p4 = UUID.randomUUID();
        String token = encodeStacks(List.of(new FakeItemStack(Material.IRON_INGOT, 5)));

        journal.createPrepared(fixedPrepared("order-rec-1", p1, 500L, "charge-rec-1"));
        journal.createPrepared(
                barterPrepared("order-rec-2", p2, 300L, "charge-rec-2", token));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "order-rec-2", token, "materials_acquired_pending_return", 1_100L));
        journal.createPrepared(fixedPrepared("order-rec-3", p3, 700L, "charge-rec-3"));
        journal.createPrepared(fixedPrepared("order-rec-4", p4, 900L, "charge-rec-4"));

        PlayerHarness harness = new PlayerHarness(p1, 4);
        VillagerPurchaseService service = serviceWithSeams(journal, harness);
        List<CurrencyService.ChargeLookupRequest> lookups = new ArrayList<>();
        service.setChargeLookupFunctionForTest(
                request -> {
                    lookups.add(request);
                    return CompletableFuture.completedFuture(
                            switch (request.idempotencyKey().value()) {
                                case "charge-rec-1", "charge-rec-2" ->
                                        CurrencyService.ChargeLookupResult.notFound();
                                case "charge-rec-3" ->
                                        CurrencyService.ChargeLookupResult.found(
                                                new OperationId("op-rec-3"),
                                                OperationStatus.COMMITTED);
                                default -> CurrencyService.ChargeLookupResult.payloadMismatch();
                            });
                });
        List<String> refundCalls = new ArrayList<>();
        service.setRefundPostingFunctionForTest(
                (playerId, amount, refundKey, reason) -> {
                    refundCalls.add(playerId + "|" + amount + "|" + refundKey + "|" + reason);
                    return CompletableFuture.completedFuture(okCommitted());
                });

        VillagerPurchaseService.ReconcileSummary summary =
                service.reconcilePendingOrdersAsync(null).join();

        assertEquals(4, summary.inspected());
        assertEquals(2, summary.resolved(), "NOT_FOUND reject + FOUND refund terminal: " + summary);
        assertEquals(1, summary.awaitingClaim(), "NOT_FOUND barter materials become claimable");
        assertEquals(1, summary.manualReview(), "PAYLOAD_MISMATCH must never be guessed");
        assertEquals(0, summary.errors());
        assertEquals(
                VillagerPurchaseJournal.State.REJECTED,
                journal.findById("order-rec-1").orElseThrow().state());
        VillagerPurchaseJournal.OrderRecord rec2 = journal.findById("order-rec-2").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.PREPARED, rec2.state());
        assertEquals(
                VillagerPurchaseService.MATERIAL_RETURN_UNCONFIRMED_REASON, rec2.reason());
        assertTrue(rec2.hasMaterialReturnObligation());
        VillagerPurchaseJournal.OrderRecord rec3 = journal.findById("order-rec-3").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.REFUNDED, rec3.state());
        assertTrue(rec3.isCoinRefundConfirmed(), "FOUND+COMMITTED refunds under the fixed key");
        assertEquals(
                VillagerPurchaseJournal.State.PREPARED,
                journal.findById("order-rec-4").orElseThrow().state());

        CurrencyService.ChargeLookupRequest rec3Lookup =
                lookups.stream()
                        .filter(r -> "charge-rec-3".equals(r.idempotencyKey().value()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(p3.toString(), rec3Lookup.playerId().value());
        assertEquals("fugu_coin", rec3Lookup.currencyId());
        assertEquals("unused:sink", rec3Lookup.sinkAccountId());
        assertEquals(700L, rec3Lookup.amountMinor());
        assertEquals("trader_buy", rec3Lookup.reason());
        assertEquals(
                List.of(p3 + "|700|charge-rec-3-refund-0|trader_buy_refund"),
                refundCalls,
                "only the charged order refunds, exactly once under its fixed derived key");

        // The NOT_FOUND barter order is now owner-claimable through /shop claim.
        PlayerHarness p2Harness = new PlayerHarness(p2, 4);
        VillagerPurchaseService p2Service = serviceWithSeams(journal, p2Harness);
        assertEquals(1, p2Service.claimPendingForPlayer(p2Harness.player).claimedOrders());
        assertEquals(5, p2Harness.totalOf(Material.IRON_INGOT));
        journal.close();
    }

    @Test
    void reconcileRefundPendingResendsIdempotentlyOnce() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        journal.createPrepared(fixedPrepared("order-rec-rp", playerUuid, 500L, "charge-rec-rp"));
        assertTrue(journal.markChargeConfirmed("order-rec-rp", "charge_confirmed", 1_100L));
        assertTrue(
                journal.transitionToRefundPending(
                        "order-rec-rp", "charge-rec-rp-refund-0", 500L, "trader_buy_refund", 1_200L));

        PlayerHarness harness = new PlayerHarness(playerUuid, 4);
        VillagerPurchaseService service = serviceWithSeams(journal, harness);
        List<CurrencyService.ChargeLookupRequest> lookups = new ArrayList<>();
        service.setChargeLookupFunctionForTest(
                request -> {
                    lookups.add(request);
                    return CompletableFuture.completedFuture(
                            CurrencyService.ChargeLookupResult.error());
                });
        List<String> refundCalls = new ArrayList<>();
        service.setRefundPostingFunctionForTest(
                (playerId, amount, refundKey, reason) -> {
                    refundCalls.add(amount + "|" + refundKey + "|" + reason);
                    return CompletableFuture.completedFuture(okCommitted());
                });

        VillagerPurchaseService.ReconcileSummary first =
                service.reconcilePendingOrdersAsync(null).join();
        assertEquals(1, first.inspected());
        assertEquals(1, first.resolved());
        assertEquals(0, first.errors());
        assertTrue(lookups.isEmpty(), "REFUND_PENDING resend needs no charge lookup");
        assertEquals(
                VillagerPurchaseJournal.State.REFUNDED,
                journal.findById("order-rec-rp").orElseThrow().state());
        assertEquals(List.of("500|charge-rec-rp-refund-0|trader_buy_refund"), refundCalls);

        // Terminal orders leave the pending set: a second reconciliation resends nothing.
        VillagerPurchaseService.ReconcileSummary second =
                service.reconcilePendingOrdersAsync(null).join();
        assertEquals(0, second.inspected());
        assertEquals(0, second.resolved());
        assertEquals(1, refundCalls.size(), "fixed-key resend is idempotent after terminal");
        journal.close();
    }

    @Test
    void reconcileChargeConfirmedCompletesDeliveredPendingRefundsUndeliveredAndAwaitsHeld()
            throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        createChargeConfirmedFixed(journal, "order-cc-undelivered", playerUuid, 500L, "charge-cc-1");
        createChargeConfirmedFixed(journal, "order-cc-delivered", playerUuid, 600L, "charge-cc-2");
        assertTrue(
                journal.markDeliveredPending("order-cc-delivered", "delivered_pending", 1_500L));
        createChargeConfirmedFixed(journal, "order-cc-held", playerUuid, 700L, "charge-cc-3");
        assertTrue(
                journal.holdDeliveryForClaim(
                        "order-cc-held",
                        "STONE:1",
                        VillagerPurchaseJournal.DELIVERY_HELD_FOR_CLAIM_REASON,
                        1_600L));

        PlayerHarness harness = new PlayerHarness(playerUuid, 4);
        VillagerPurchaseService service = serviceWithSeams(journal, harness);
        List<String> refundCalls = new ArrayList<>();
        service.setRefundPostingFunctionForTest(
                (playerId, amount, refundKey, reason) -> {
                    refundCalls.add(amount + "|" + refundKey);
                    return CompletableFuture.completedFuture(okCommitted());
                });

        VillagerPurchaseService.ReconcileSummary summary =
                service.reconcilePendingOrdersAsync(null).join();
        assertEquals(3, summary.inspected());
        assertEquals(2, summary.resolved());
        assertEquals(1, summary.awaitingClaim());
        assertEquals(0, summary.errors(), "summary=" + summary);
        assertEquals(
                VillagerPurchaseJournal.State.REFUNDED,
                journal.findById("order-cc-undelivered").orElseThrow().state());
        assertEquals(
                VillagerPurchaseJournal.State.COMPLETED,
                journal.findById("order-cc-delivered").orElseThrow().state());
        VillagerPurchaseJournal.OrderRecord held =
                journal.findById("order-cc-held").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.CHARGE_CONFIRMED, held.state());
        assertTrue(held.hasDeliveryClaimPending(), "held goods stay owner-claimable, not refunded");
        assertEquals(List.of("500|charge-cc-1-refund-0"), refundCalls);
        journal.close();
    }

    @Test
    void operatorResolveCoversAllFourActions() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        PlayerHarness harness = new PlayerHarness(playerUuid, 4);
        String token = encodeStacks(List.of(new FakeItemStack(Material.IRON_INGOT, 5)));

        // COMPLETE_DELIVERED: only a delivered-pending row may complete.
        createChargeConfirmedFixed(journal, "op-complete", playerUuid, 500L, "charge-op-1");
        assertTrue(journal.markDeliveredPending("op-complete", "delivered_pending", 1_500L));
        createChargeConfirmedFixed(journal, "op-complete-ng", playerUuid, 500L, "charge-op-2");
        // REJECT_NO_LOSS: unresolved acquisition becomes NOT_ACQUIRED, then REJECTED.
        journal.createPrepared(
                barterPrepared("op-reject", playerUuid, 300L, "charge-op-3", token));
        // ENABLE_MATERIAL_CLAIM: unknown acquisition becomes the claimable hold.
        journal.createPrepared(
                barterPrepared("op-enable", playerUuid, 300L, "charge-op-4", token));
        assertTrue(
                journal.markAcquisitionUnknown("op-enable", "acquisition_unknown", 1_200L));
        // MARK_MATERIAL_RETURNED: coin-confirmed refund-pending obligation clears + terminates.
        journal.createPrepared(
                barterPrepared("op-mark", playerUuid, 300L, "charge-op-5", token));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "op-mark", token, "materials_acquired_pending_return", 1_100L));
        assertTrue(journal.markChargeConfirmed("op-mark", "charge_confirmed", 1_200L));
        assertTrue(
                journal.transitionToRefundPending(
                        "op-mark", "charge-op-5-refund-0", 300L, "villager_barter_refund", 1_300L));
        assertTrue(
                journal.markCoinRefundConfirmed(
                        "op-mark", playerUuid.toString(), "charge-op-5-refund-0", 300L, 1_400L));
        // Legacy RETURN_CONFIRMED row (planted raw like an older build): only OP may clear it.
        journal.createPrepared(
                barterPrepared("op-mark-legacy", playerUuid, 300L, "charge-op-6", token));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "op-mark-legacy",
                        token,
                        "materials_acquired_pending_return",
                        1_100L));
        assertTrue(journal.markChargeConfirmed("op-mark-legacy", "charge_confirmed", 1_200L));
        assertTrue(
                journal.transitionToRefundPending(
                        "op-mark-legacy",
                        "charge-op-6-refund-0",
                        300L,
                        "villager_barter_refund",
                        1_300L));
        assertTrue(
                journal.markCoinRefundConfirmed(
                        "op-mark-legacy",
                        playerUuid.toString(),
                        "charge-op-6-refund-0",
                        300L,
                        1_400L));
        Class.forName("org.sqlite.JDBC");
        try (Connection conn =
                        DriverManager.getConnection("jdbc:sqlite:" + dbPath().toAbsolutePath());
                PreparedStatement ps =
                        conn.prepareStatement(
                                "UPDATE purchase_orders SET material_return_state='RETURN_CONFIRMED'"
                                        + " WHERE order_id=?")) {
            ps.setString(1, "op-mark-legacy");
            assertEquals(1, ps.executeUpdate());
        }
        assertTrue(
                journal.findById("op-mark-legacy").orElseThrow().blocksTerminalTransition(),
                "legacy RETURN_CONFIRMED still blocks until an operator resolves it");

        VillagerPurchaseService service = serviceWithSeams(journal, harness);

        VillagerPurchaseService.OperatorResolveResult completed =
                service.resolveOrderByOperator(
                        "op-complete",
                        VillagerPurchaseService.OperatorResolveAction.COMPLETE_DELIVERED,
                        "operator",
                        "audit-complete");
        assertTrue(completed.ok(), completed.message());
        assertEquals(
                VillagerPurchaseJournal.State.COMPLETED,
                journal.findById("op-complete").orElseThrow().state());
        VillagerPurchaseService.OperatorResolveResult refusedComplete =
                service.resolveOrderByOperator(
                        "op-complete-ng",
                        VillagerPurchaseService.OperatorResolveAction.COMPLETE_DELIVERED,
                        "operator",
                        "audit-complete-ng");
        assertFalse(refusedComplete.ok());
        assertEquals(
                VillagerPurchaseJournal.State.CHARGE_CONFIRMED,
                journal.findById("op-complete-ng").orElseThrow().state());

        VillagerPurchaseService.OperatorResolveResult rejected =
                service.resolveOrderByOperator(
                        "op-reject",
                        VillagerPurchaseService.OperatorResolveAction.REJECT_NO_LOSS,
                        "operator",
                        "audit-reject");
        assertTrue(rejected.ok(), rejected.message());
        VillagerPurchaseJournal.OrderRecord rejectedRecord =
                journal.findById("op-reject").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.REJECTED, rejectedRecord.state());
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.NOT_ACQUIRED,
                rejectedRecord.materialReturnState());

        VillagerPurchaseService.OperatorResolveResult enabled =
                service.resolveOrderByOperator(
                        "op-enable",
                        VillagerPurchaseService.OperatorResolveAction.ENABLE_MATERIAL_CLAIM,
                        "operator",
                        "audit-enable");
        assertTrue(enabled.ok(), enabled.message());
        VillagerPurchaseJournal.OrderRecord enabledRecord =
                journal.findById("op-enable").orElseThrow();
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                enabledRecord.materialReturnState());
        assertTrue(
                VillagerPurchaseService.isMaterialClaimable(enabledRecord),
                "enabled PREPARED order must be /shop claim-able");

        VillagerPurchaseService.OperatorResolveResult marked =
                service.resolveOrderByOperator(
                        "op-mark",
                        VillagerPurchaseService.OperatorResolveAction.MARK_MATERIAL_RETURNED,
                        "operator",
                        "audit-mark");
        assertTrue(marked.ok(), marked.message());
        VillagerPurchaseJournal.OrderRecord markedRecord =
                journal.findById("op-mark").orElseThrow();
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.NONE,
                markedRecord.materialReturnState());
        assertEquals(VillagerPurchaseJournal.State.REFUNDED, markedRecord.state());

        VillagerPurchaseService.OperatorResolveResult legacyMarked =
                service.resolveOrderByOperator(
                        "op-mark-legacy",
                        VillagerPurchaseService.OperatorResolveAction.MARK_MATERIAL_RETURNED,
                        "operator",
                        "audit-mark-legacy");
        assertTrue(legacyMarked.ok(), legacyMarked.message());
        VillagerPurchaseJournal.OrderRecord legacyRecord =
                journal.findById("op-mark-legacy").orElseThrow();
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.NONE,
                legacyRecord.materialReturnState());
        assertEquals(VillagerPurchaseJournal.State.REFUNDED, legacyRecord.state());

        // The enabled material hold is received by the owner claim exactly once.
        VillagerPurchaseService.ClaimSummary claim =
                service.claimPendingForPlayer(harness.player);
        assertEquals(1, claim.claimedOrders());
        assertEquals(5, harness.totalOf(Material.IRON_INGOT));
        assertEquals(
                VillagerPurchaseJournal.State.REJECTED,
                journal.findById("op-enable").orElseThrow().state());
        journal.close();
    }

    @Test
    void pendingGuidanceSeparatesClaimableFromReconcilingAndWireWaitsClaim() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID claimablePlayer = UUID.randomUUID();
        UUID reconcilingPlayer = UUID.randomUUID();
        String token = encodeStacks(List.of(new FakeItemStack(Material.IRON_INGOT, 5)));

        createChargeConfirmedFixed(
                journal, "guide-held", claimablePlayer, 500L, "charge-guide-1");
        assertTrue(
                journal.holdDeliveryForClaim(
                        "guide-held",
                        "STONE:1",
                        VillagerPurchaseJournal.DELIVERY_HELD_FOR_CLAIM_REASON,
                        1_200L));
        journal.createPrepared(
                barterPrepared("guide-reconciling", reconcilingPlayer, 300L, "charge-guide-2", token));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "guide-reconciling",
                        token,
                        "materials_acquired_pending_return",
                        1_100L));

        PlayerHarness claimableHarness = new PlayerHarness(claimablePlayer, 4);
        PlayerHarness reconcilingHarness = new PlayerHarness(reconcilingPlayer, 4);
        VillagerPurchaseService service = serviceWithSeams(journal, claimableHarness);

        service.tryBuy(claimableHarness.player, null, null);
        assertEquals(
                List.of(VillagerPurchaseService.CLAIMABLE_PENDING_MESSAGE),
                claimableHarness.sent);
        service.tryBuy(reconcilingHarness.player, null, null);
        assertEquals(
                List.of(VillagerPurchaseService.RECONCILING_PENDING_MESSAGE),
                reconcilingHarness.sent);

        List<VillagerPurchaseService.CompanionBuyResult> results = new ArrayList<>();
        service.tryCompanionBuy(claimableHarness.player, null, 0, 1, results::add);
        assertEquals(1, results.size());
        assertFalse(results.get(0).ok());
        assertEquals(VillagerPurchaseService.CLAIMABLE_PENDING_MESSAGE, results.get(0).message());

        // A wire call in flight makes claim wait without any side effect.
        service.beginWireCall(claimablePlayer);
        VillagerPurchaseService.ClaimSummary waiting =
                service.claimPendingForPlayer(claimableHarness.player);
        assertEquals(0, waiting.claimedOrders());
        assertEquals(
                "決済処理の応答待ちです。数秒後にもう一度 /shop claim をお試しください",
                waiting.message());
        assertEquals(0, claimableHarness.saverCalls);
        service.endWireCall(claimablePlayer);

        VillagerPurchaseService.ClaimSummary claimed =
                service.claimPendingForPlayer(claimableHarness.player);
        assertEquals(1, claimed.claimedOrders());
        assertEquals(1, claimableHarness.totalOf(Material.STONE));
        journal.close();
    }

    @Test
    void claimGuardsOfflineAndUnavailableJournal() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        PlayerHarness harness = new PlayerHarness(playerUuid, 2);
        VillagerPurchaseService service = serviceWithSeams(journal, harness);

        assertEquals(
                "オンラインのプレイヤーのみ実行できます",
                service.claimPendingForPlayer(null).message());
        harness.online = false;
        assertEquals(
                "オンラインのプレイヤーのみ実行できます",
                service.claimPendingForPlayer(harness.player).message());
        harness.online = true;

        VillagerPurchaseService unavailable = new VillagerPurchaseService(null, false);
        assertTrue(unavailable.isJournalUnavailable());
        assertEquals(
                "現在購入台帳が利用できないため受け取れません",
                unavailable.claimPendingForPlayer(harness.player).message());
        assertEquals(0, harness.saverCalls);
        journal.close();
    }

    @Test
    void barterSaverFailureConvergesRecordsAndReconcileNeverRefunds() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        PlayerHarness harness = new PlayerHarness(playerUuid, 4);
        String token = encodeStacks(List.of(new FakeItemStack(Material.IRON_INGOT, 5)));
        journal.createPrepared(
                barterPrepared("order-barter-saverfail", playerUuid, 300L, "charge-bsf-1", token));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "order-barter-saverfail",
                        token,
                        "materials_acquired_pending_return",
                        1_100L));
        assertTrue(
                journal.markChargeConfirmed("order-barter-saverfail", "charge_confirmed", 1_200L));
        VillagerPurchaseService service = serviceWithSeams(journal, harness);

        // The barter SAVER_FAILED path (/patrol A P1-1): books must converge immediately.
        assertTrue(service.recordBarterDeliveredPendingAfterSaverFailure("order-barter-saverfail"));
        VillagerPurchaseJournal.OrderRecord recorded =
                journal.findById("order-barter-saverfail").orElseThrow();
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.CONSUMED_DELIVERED,
                recorded.materialReturnState());
        assertNotNull(recorded.deliveredAtMsOrNull());
        assertTrue(inMemoryDeliveredOf(service).contains("order-barter-saverfail"));

        List<String> refundCalls = new ArrayList<>();
        service.setRefundPostingFunctionForTest(
                (playerId, amount, refundKey, reason) -> {
                    refundCalls.add(refundKey);
                    return CompletableFuture.completedFuture(okCommitted());
                });
        VillagerPurchaseService.ReconcileSummary summary =
                service.reconcilePendingOrdersAsync(null).join();
        assertEquals(1, summary.resolved());
        assertEquals(0, summary.errors(), "summary=" + summary);
        assertTrue(refundCalls.isEmpty(), "saver-failed barter grant must never be refunded");
        assertEquals(
                VillagerPurchaseJournal.State.COMPLETED,
                journal.findById("order-barter-saverfail").orElseThrow().state());
        assertFalse(inMemoryDeliveredOf(service).contains("order-barter-saverfail"));
        journal.close();
    }

    @Test
    void barterInMemoryDeliveredWithoutRecordsReconcileConvergesWithoutRefund() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        PlayerHarness harness = new PlayerHarness(playerUuid, 4);
        String token = encodeStacks(List.of(new FakeItemStack(Material.IRON_INGOT, 5)));
        journal.createPrepared(
                barterPrepared("order-barter-inmem", playerUuid, 300L, "charge-bim-1", token));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "order-barter-inmem", token, "materials_acquired_pending_return", 1_100L));
        assertTrue(journal.markChargeConfirmed("order-barter-inmem", "charge_confirmed", 1_200L));
        VillagerPurchaseService service = serviceWithSeams(journal, harness);
        // Simulate addItem already granted in memory while no durable record landed yet.
        inMemoryDeliveredOf(service).add("order-barter-inmem");

        List<String> refundCalls = new ArrayList<>();
        service.setRefundPostingFunctionForTest(
                (playerId, amount, refundKey, reason) -> {
                    refundCalls.add(refundKey);
                    return CompletableFuture.completedFuture(okCommitted());
                });
        VillagerPurchaseService.ReconcileSummary summary =
                service.reconcilePendingOrdersAsync(null).join();
        assertEquals(1, summary.resolved(), "summary=" + summary);
        assertEquals(0, summary.errors());
        assertTrue(refundCalls.isEmpty(), "in-memory grant must converge records, never refund");
        VillagerPurchaseJournal.OrderRecord done =
                journal.findById("order-barter-inmem").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.COMPLETED, done.state());
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.CONSUMED_DELIVERED,
                done.materialReturnState());
        assertFalse(inMemoryDeliveredOf(service).contains("order-barter-inmem"));
        journal.close();
    }

    @Test
    void refundSchedulerFailureCompletesReconcileFutureWithError() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        PlayerHarness harness = new PlayerHarness(playerUuid, 4);
        journal.createPrepared(fixedPrepared("order-sched-fail", playerUuid, 500L, "charge-sf-1"));
        assertTrue(journal.markChargeConfirmed("order-sched-fail", "charge_confirmed", 1_100L));
        assertTrue(
                journal.transitionToRefundPending(
                        "order-sched-fail", "charge-sf-1-refund-0", 500L, "trader_buy_refund", 1_200L));
        VillagerPurchaseService service = serviceWithSeams(journal, harness);
        service.setMainThreadSchedulerForTest(
                task -> {
                    throw new IllegalStateException("scheduler boom");
                });
        List<String> refundCalls = new ArrayList<>();
        List<Boolean> wireActiveInsidePoster = new ArrayList<>();
        service.setRefundPostingFunctionForTest(
                (playerId, amount, refundKey, reason) -> {
                    refundCalls.add(amount + "|" + refundKey + "|" + reason);
                    wireActiveInsidePoster.add(service.isWireCallActive(playerId));
                    return CompletableFuture.completedFuture(okCommitted());
                });

        // Must complete (as ERROR) instead of hanging forever on the lost main-thread hop.
        VillagerPurchaseService.ReconcileSummary summary =
                service.reconcilePendingOrdersAsync(null).get(10, TimeUnit.SECONDS);
        assertEquals(1, summary.inspected());
        assertEquals(0, summary.resolved());
        assertEquals(1, summary.errors(), "summary=" + summary);
        assertEquals(List.of("500|charge-sf-1-refund-0|trader_buy_refund"), refundCalls);
        assertEquals(List.of(true), wireActiveInsidePoster, "refund wire begins before posting");
        assertFalse(service.isWireCallActive(playerUuid), "scheduling fallback ends the wire count");
        assertEquals(
                VillagerPurchaseJournal.State.REFUND_PENDING,
                journal.findById("order-sched-fail").orElseThrow().state());
        journal.close();
    }

    @Test
    void wireRefcountKeepsChainActiveAcrossChargeToRefundCallback() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        PlayerHarness harness = new PlayerHarness(playerUuid, 2);
        VillagerPurchaseService service = serviceWithSeams(journal, harness);

        assertFalse(service.isWireCallActive(playerUuid));
        service.beginWireCall(playerUuid);
        service.beginWireCall(playerUuid);
        service.endWireCall(playerUuid);
        assertTrue(service.isWireCallActive(playerUuid), "one chained call still in flight");
        service.endWireCall(playerUuid);
        assertFalse(service.isWireCallActive(playerUuid));
        service.endWireCall(playerUuid);
        assertFalse(service.isWireCallActive(playerUuid), "extra end stays inactive, never negative");

        // Charge callback begins the refund RPC before the tracked charge call ends.
        boolean awaiting =
                service.dispatchChargeTracked(
                        playerUuid,
                        () -> CompletableFuture.completedFuture("ok"),
                        task -> task.run(),
                        (result, error) -> service.beginWireCall(playerUuid),
                        ex -> {});
        assertTrue(awaiting);
        assertTrue(
                service.isWireCallActive(playerUuid),
                "charge->refund chain must not flicker inactive between callbacks");
        service.endWireCall(playerUuid);
        assertFalse(service.isWireCallActive(playerUuid));
        journal.close();
    }

    @Test
    void operatorResolveGuardsWireActiveAndUnreconciledChargeOrders() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        PlayerHarness harness = new PlayerHarness(playerUuid, 4);
        String token = encodeStacks(List.of(new FakeItemStack(Material.IRON_INGOT, 5)));

        journal.createPrepared(fixedPrepared("op-reject-none", playerUuid, 500L, "charge-opg-1"));
        journal.createPrepared(
                barterPrepared("op-reject-acquired", playerUuid, 300L, "charge-opg-2", token));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "op-reject-acquired", token, "materials_acquired_pending_return", 1_100L));
        createChargeConfirmedFixed(journal, "op-complete-wire", playerUuid, 500L, "charge-opg-3");
        assertTrue(journal.markDeliveredPending("op-complete-wire", "delivered_pending", 1_500L));
        VillagerPurchaseService service = serviceWithSeams(journal, harness);

        // Priced PREPARED/NONE may already have sent its charge: reconcile first, never reject.
        VillagerPurchaseService.OperatorResolveResult noneRejected =
                service.resolveOrderByOperator(
                        "op-reject-none",
                        VillagerPurchaseService.OperatorResolveAction.REJECT_NO_LOSS,
                        "operator",
                        "audit");
        assertFalse(noneRejected.ok());
        assertTrue(
                noneRejected.message().contains("課金送出済みの可能性があるため先に"),
                noneRejected.message());
        assertTrue(
                noneRejected.message().contains("reconcile op-reject-none"), noneRejected.message());
        assertEquals(
                VillagerPurchaseJournal.State.PREPARED,
                journal.findById("op-reject-none").orElseThrow().state());

        // Priced PREPARED/ACQUIRED is in the same unreconciled-charge suspicion.
        VillagerPurchaseService.OperatorResolveResult acquiredRejected =
                service.resolveOrderByOperator(
                        "op-reject-acquired",
                        VillagerPurchaseService.OperatorResolveAction.REJECT_NO_LOSS,
                        "operator",
                        "audit");
        assertFalse(acquiredRejected.ok());
        assertTrue(
                acquiredRejected.message().contains("課金送出済みの可能性があるため先に"),
                acquiredRejected.message());
        assertEquals(
                VillagerPurchaseJournal.State.PREPARED,
                journal.findById("op-reject-acquired").orElseThrow().state());

        // Wire-active owner: operator resolution is refused with no side effect.
        service.beginWireCall(playerUuid);
        VillagerPurchaseService.OperatorResolveResult wireRefused =
                service.resolveOrderByOperator(
                        "op-complete-wire",
                        VillagerPurchaseService.OperatorResolveAction.COMPLETE_DELIVERED,
                        "operator",
                        "audit");
        assertFalse(wireRefused.ok());
        assertTrue(wireRefused.message().contains("通信中"), wireRefused.message());
        assertEquals(
                VillagerPurchaseJournal.State.CHARGE_CONFIRMED,
                journal.findById("op-complete-wire").orElseThrow().state());
        service.endWireCall(playerUuid);

        VillagerPurchaseService.OperatorResolveResult completed =
                service.resolveOrderByOperator(
                        "op-complete-wire",
                        VillagerPurchaseService.OperatorResolveAction.COMPLETE_DELIVERED,
                        "operator",
                        "audit");
        assertTrue(completed.ok(), completed.message());
        assertEquals(
                VillagerPurchaseJournal.State.COMPLETED,
                journal.findById("op-complete-wire").orElseThrow().state());
        journal.close();
    }

    @Test
    void reconcileSingleFlightGuardBlocksConcurrentRunAndOperator() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        PlayerHarness harness = new PlayerHarness(playerUuid, 4);
        journal.createPrepared(fixedPrepared("order-single-flight", playerUuid, 500L, "charge-sf-9"));
        VillagerPurchaseService service = serviceWithSeams(journal, harness);
        CompletableFuture<CurrencyService.ChargeLookupResult> lookupFuture =
                new CompletableFuture<>();
        service.setChargeLookupFunctionForTest(request -> lookupFuture);

        CompletableFuture<VillagerPurchaseService.ReconcileSummary> first =
                service.reconcilePendingOrdersAsync(null);
        VillagerPurchaseService.ReconcileSummary blocked =
                service.reconcilePendingOrdersAsync(null).join();
        assertEquals(0, blocked.inspected());
        assertEquals(1, blocked.errors());
        assertTrue(
                blocked.details().stream().anyMatch(d -> d.contains("already in progress")),
                blocked.details().toString());

        VillagerPurchaseService.OperatorResolveResult operatorDuring =
                service.resolveOrderByOperator(
                        "order-single-flight",
                        VillagerPurchaseService.OperatorResolveAction.REJECT_NO_LOSS,
                        "operator",
                        "audit");
        assertFalse(operatorDuring.ok());
        assertTrue(operatorDuring.message().contains("照合処理中"), operatorDuring.message());

        lookupFuture.complete(CurrencyService.ChargeLookupResult.notFound());
        VillagerPurchaseService.ReconcileSummary firstSummary = first.get(10, TimeUnit.SECONDS);
        assertEquals(1, firstSummary.inspected());
        assertEquals(1, firstSummary.resolved(), "summary=" + firstSummary);
        assertEquals(
                VillagerPurchaseJournal.State.REJECTED,
                journal.findById("order-single-flight").orElseThrow().state());

        // Guard released on completion: a later run proceeds (nothing pending anymore).
        VillagerPurchaseService.ReconcileSummary after =
                service.reconcilePendingOrdersAsync(null).join();
        assertEquals(0, after.inspected());
        assertEquals(0, after.errors());
        journal.close();
    }

    @Test
    void claimAbortsWhenJournalRefreshFails() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        PlayerHarness harness = new PlayerHarness(playerUuid, 4);
        createChargeConfirmedFixed(journal, "order-claim-refresh", playerUuid, 500L, "charge-cr-1");
        assertTrue(
                journal.holdDeliveryForClaim(
                        "order-claim-refresh",
                        "STONE:1",
                        VillagerPurchaseJournal.DELIVERY_HELD_FOR_CLAIM_REASON,
                        1_200L));
        VillagerPurchaseService service = serviceWithSeams(journal, harness);
        journal.close();

        VillagerPurchaseService.ClaimSummary summary =
                service.claimPendingForPlayer(harness.player);
        assertEquals(0, summary.claimedOrders());
        assertEquals("現在購入台帳を読み取れないため受け取れません", summary.message());
        assertEquals(0, harness.saverCalls);
        assertEquals(0, harness.totalOf(Material.STONE));
    }

    @Test
    void claimJournalRecordFailureRetriesRecordWithoutRegranting() throws Exception {
        VillagerPurchaseJournal journal = initializeAt(dbPath());
        UUID playerUuid = UUID.randomUUID();
        PlayerHarness harness = new PlayerHarness(playerUuid, 4);
        createChargeConfirmedFixed(
                journal, "order-claim-retry", playerUuid, 500L, "charge-claim-retry-1");
        assertTrue(
                journal.holdDeliveryForClaim(
                        "order-claim-retry",
                        "STONE:2",
                        VillagerPurchaseJournal.DELIVERY_HELD_FOR_CLAIM_REASON,
                        1_200L));
        VillagerPurchaseService service = serviceWithSeams(journal, harness);

        AtomicInteger commitCalls = new AtomicInteger();
        VillagerPurchaseJournal.beforeCommitHookForTest =
                () -> {
                    if (commitCalls.incrementAndGet() == 2) {
                        throw new IllegalStateException("commit boom");
                    }
                };
        try {
            VillagerPurchaseService.ClaimSummary first =
                    service.claimPendingForPlayer(harness.player);
            assertEquals(0, first.claimedOrders(), "first journal record fails after the grant");
        } finally {
            VillagerPurchaseJournal.beforeCommitHookForTest = null;
        }
        assertEquals(2, harness.totalOf(Material.STONE), "grant landed in memory exactly once");
        assertEquals(1, harness.saverCalls);
        assertTrue(
                inMemoryClaimedOf(service).contains("order-claim-retry"),
                "claimed-but-unrecorded marker must survive the record failure");
        assertTrue(
                journal.findById("order-claim-retry").orElseThrow().hasDeliveryClaimPending());

        VillagerPurchaseService.ClaimSummary second =
                service.claimPendingForPlayer(harness.player);
        assertEquals(1, second.claimedOrders());
        assertEquals(1, second.claimedStacks());
        assertEquals(2, harness.totalOf(Material.STONE), "retry must never grant a second copy");
        assertEquals(1, harness.saverCalls, "retry must not save again");
        assertFalse(inMemoryClaimedOf(service).contains("order-claim-retry"));
        assertEquals(
                VillagerPurchaseJournal.State.COMPLETED,
                journal.findById("order-claim-retry").orElseThrow().state());
        journal.close();
    }
}
