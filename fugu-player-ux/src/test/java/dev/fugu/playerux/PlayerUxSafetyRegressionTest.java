package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.state.CoreLocalState;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.UnsafeValues;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for BUG-008, BUG-049, and BUG-053. */
final class PlayerUxSafetyRegressionTest {
    private static final class StubStack extends ItemStack {
        private final Material material;
        private final int amount;

        StubStack(Material material, int amount) {
            this.material = material;
            this.amount = amount;
        }

        @Override
        public Material getType() {
            return material;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public boolean isEmpty() {
            return material.isAir() || amount <= 0;
        }

        @Override
        public byte[] serializeAsBytes() {
            return (material.name() + ":" + amount).getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public ItemStack clone() {
            return new StubStack(material, amount);
        }
    }

    @Test
    void bug049EscrowPayingFlagTracksInFlightPayment() {
        DeathEscrow escrow =
                new DeathEscrow(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "world",
                        0,
                        64,
                        0,
                        System.currentTimeMillis(),
                        System.currentTimeMillis() + 60_000L,
                        List.of(),
                        DeathEscrow.Status.OPEN);
        assertFalse(escrow.isPaying());
        escrow.setPaying(true);
        assertTrue(escrow.isPaying());
        escrow.setPaying(false);
        assertFalse(escrow.isPaying());
    }

    @Test
    void bug053SafeGroundSearchRejectsHazardousBlocks() {
        assertTrue(SafeGroundSearch.isHazardousMaterial(Material.FIRE));
        assertTrue(SafeGroundSearch.isHazardousMaterial(Material.SOUL_FIRE));
        assertTrue(SafeGroundSearch.isHazardousMaterial(Material.CAMPFIRE));
        assertTrue(SafeGroundSearch.isHazardousMaterial(Material.SOUL_CAMPFIRE));
        assertTrue(SafeGroundSearch.isHazardousMaterial(Material.CACTUS));
        assertTrue(SafeGroundSearch.isHazardousMaterial(Material.WITHER_ROSE));
        assertTrue(SafeGroundSearch.isHazardousMaterial(Material.POWDER_SNOW));
        assertTrue(SafeGroundSearch.isHazardousMaterial(Material.LAVA));
        assertTrue(SafeGroundSearch.isHazardousMaterial(Material.MAGMA_BLOCK));
        assertFalse(SafeGroundSearch.isHazardousMaterial(Material.GRASS_BLOCK));
        assertFalse(SafeGroundSearch.isHazardousMaterial(Material.STONE));
    }

    @Test
    void bug008CloseSaveFailureAbortsDeliveryDropsAndRefundsThenRecoversAfterRestart(
            @TempDir Path tempDir) throws Exception {
        AtomicBoolean failSave = new AtomicBoolean(false);
        AtomicInteger chargeCalls = new AtomicInteger();
        AtomicInteger refundCalls = new AtomicInteger();
        List<ItemStack> droppedWorldItems = new ArrayList<>();
        List<ItemStack> givenPlayerItems = new ArrayList<>();

        CurrencyService currency =
                new CurrencyService() {
                    @Override
                    public BalanceResult getBalance(BalanceRequest request) {
                        return BalanceResult.error(FuguErrorCode.OK);
                    }

                    @Override
                    public PostingResult postSourceReward(PostingRequest request) {
                        return PostingResult.committed(new OperationId("src"), false);
                    }

                    @Override
                    public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
                        chargeCalls.incrementAndGet();
                        return CompletableFuture.completedFuture(
                                PostingResult.held(new OperationId("hold-" + chargeCalls.get()), false));
                    }

                    @Override
                    public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
                        return CompletableFuture.completedFuture(
                                PostingResult.committed(request.holdOperationId(), false));
                    }

                    @Override
                    public CompletableFuture<PostingResult> transferAsync(TransferRequest request) {
                        refundCalls.incrementAndGet();
                        return CompletableFuture.completedFuture(
                                PostingResult.committed(new OperationId("ref-" + refundCalls.get()), false));
                    }
                };

        Fixture fx = createFixture(tempDir, currency, droppedWorldItems);
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000d01");
            Player player = fakePlayer(playerId, fx.world(), givenPlayerItems);
            Location deathLoc = new Location(fx.world(), 10, 64, 10);

            DeathEscrowStore.SyncPersistence hook =
                    (yaml, target) -> {
                        if (failSave.get() && hasPaidEscrow(yaml)) {
                            return false;
                        }
                        yaml.save(target);
                        return true;
                    };
            DeathEscrowStore.ItemCodec itemCodec =
                    new DeathEscrowStore.ItemCodec() {
                        @Override
                        public byte[] encode(ItemStack stack) {
                            return stack.serializeAsBytes();
                        }

                        @Override
                        public ItemStack decode(byte[] bytes) {
                            String[] parts =
                                    new String(bytes, StandardCharsets.UTF_8).split(":", 2);
                            return new StubStack(
                                    Material.valueOf(parts[0]), Integer.parseInt(parts[1]));
                        }
                    };
            DeathEscrowStore store = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepPricing pricing = new DeathKeepPricing(2, 100L, 0.8d);
            DeathKeepService service = new DeathKeepService(fx.plugin(), store, pricing);

            DeathEscrow created =
                    store.create(
                            player,
                            deathLoc,
                            List.of(new StubStack(Material.DIAMOND, 2), new StubStack(Material.GOLD_INGOT, 3)));
            assertNotNull(created);
            assertTrue(Files.exists(tempDir.resolve("death-escrow.yml")));

            // Select slot 0 (DIAMOND x2), leave slot 1 (GOLD_INGOT x3) unselected, and fail CLOSED save.
            assertTrue(created.toggleSelected(0));
            failSave.set(true);
            assertTrue(service.beginPay(player, created));

            assertEquals(1, chargeCalls.get());
            assertEquals(1, refundCalls.get(), "save failure must trigger idempotent refund");
            assertTrue(givenPlayerItems.isEmpty(), "selected items must NOT be given on save failure");
            assertTrue(droppedWorldItems.isEmpty(), "unselected items must NOT be dropped on save failure");
            assertEquals(
                    DeathEscrow.Status.OPEN,
                    created.status(),
                    "markClosed must be rolled back so OPEN record on disk is not erased");
            assertTrue(created.isSettled(), "in-process re-settlement must stay blocked");
            assertFalse(service.beginPay(player, created), "re-paying in-process must be blocked");
            assertEquals(1, chargeCalls.get());

            // Crash & restart: load from the untouched OPEN YAML on disk with healthy persistence.
            failSave.set(false);
            DeathEscrowStore restartedStore = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepService restartedService = new DeathKeepService(fx.plugin(), restartedStore, pricing);
            DeathEscrow reloaded = restartedStore.openFor(playerId).orElseThrow();
            assertEquals(created.escrowId(), reloaded.escrowId());
            assertTrue(reloaded.toggleSelected(0));

            assertTrue(restartedService.beginPay(player, reloaded));
            restartedService.onWorldSaved("world");
            assertEquals(2, chargeCalls.get());
            assertEquals(1, refundCalls.get());
            assertEquals(1, givenPlayerItems.size());
            assertEquals(Material.DIAMOND, givenPlayerItems.get(0).getType());
            assertEquals(2, givenPlayerItems.get(0).getAmount());
            assertEquals(1, droppedWorldItems.size());
            assertEquals(Material.GOLD_INGOT, droppedWorldItems.get(0).getType());
            assertEquals(3, droppedWorldItems.get(0).getAmount());
            assertTrue(restartedStore.openFor(playerId).isEmpty());

            // Second restart confirms CLOSED state persisted durably (no re-buy duplication).
            DeathEscrowStore afterCloseStore = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            assertTrue(afterCloseStore.openFor(playerId).isEmpty());
        } finally {
            fx.restore();
        }
    }

    @Test
    void bug049ConsecutiveDeathDuringPayingRejectsNewEscrowAndResumesOldAfterPaymentFailure(
            @TempDir Path tempDir) throws Exception {
        AtomicBoolean holdSucceeds = new AtomicBoolean(false);
        CompletableFuture<CurrencyService.PostingResult> inFlightHold = new CompletableFuture<>();
        AtomicBoolean useDeferredHold = new AtomicBoolean(true);
        List<ItemStack> droppedWorldItems = new ArrayList<>();
        List<ItemStack> givenPlayerItems = new ArrayList<>();

        CurrencyService currency =
                new CurrencyService() {
                    @Override
                    public BalanceResult getBalance(BalanceRequest request) {
                        return BalanceResult.error(FuguErrorCode.OK);
                    }

                    @Override
                    public PostingResult postSourceReward(PostingRequest request) {
                        return PostingResult.committed(new OperationId("src"), false);
                    }

                    @Override
                    public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
                        if (useDeferredHold.get()) {
                            return inFlightHold;
                        }
                        return CompletableFuture.completedFuture(
                                holdSucceeds.get()
                                        ? PostingResult.held(new OperationId("hold-retry"), false)
                                        : PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
                    }

                    @Override
                    public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
                        return CompletableFuture.completedFuture(
                                PostingResult.committed(request.holdOperationId(), false));
                    }
                };

        Fixture fx = createFixture(tempDir, currency, droppedWorldItems);
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000d02");
            Player player = fakePlayer(playerId, fx.world(), givenPlayerItems);
            DeathEscrowStore store = new DeathEscrowStore(fx.plugin());
            DeathKeepPricing pricing = new DeathKeepPricing(2, 100L, 0.8d);
            DeathKeepService service = new DeathKeepService(fx.plugin(), store, pricing);

            // Death #1 creates escrow1; player starts paying (escrow1 enters PAYING state).
            DeathEscrow escrow1 =
                    store.create(
                            player,
                            new Location(fx.world(), 1, 64, 1),
                            List.of(new StubStack(Material.DIAMOND, 1)));
            assertNotNull(escrow1);
            assertTrue(escrow1.toggleSelected(0));
            assertTrue(service.beginPay(player, escrow1));
            assertTrue(escrow1.isPaying());

            // Consecutive Death #2 while PAYING must return null (leave vanilla drops) and NOT
            // overwrite or orphan escrow1 in openByPlayer.
            DeathEscrow escrow2 =
                    store.create(
                            player,
                            new Location(fx.world(), 2, 64, 2),
                            List.of(new StubStack(Material.EMERALD, 4)));
            assertNull(escrow2, "create() must reject new escrow while old escrow is PAYING");
            assertEquals(
                    escrow1.escrowId(),
                    store.openFor(playerId).orElseThrow().escrowId(),
                    "openByPlayer must keep old PAYING escrow");
            assertTrue(droppedWorldItems.isEmpty());

            // Old payment fails -> PAYING clears, old escrow remains open and resumable.
            inFlightHold.complete(CurrencyService.PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            assertFalse(escrow1.isPaying());
            DeathEscrow resumed = store.openFor(playerId).orElseThrow();
            assertEquals(escrow1.escrowId(), resumed.escrowId());
            assertEquals(1, resumed.items().size());
            assertEquals(Material.DIAMOND, resumed.items().get(0).getType());

            // Retry payment on the resumed old escrow succeeds and delivers DIAMOND x1.
            useDeferredHold.set(false);
            holdSucceeds.set(true);
            assertTrue(service.beginPay(player, resumed));
            assertEquals(1, givenPlayerItems.size());
            assertEquals(Material.DIAMOND, givenPlayerItems.get(0).getType());
            assertTrue(store.openFor(playerId).isEmpty());
        } finally {
            fx.restore();
        }
    }

    @Test
    void bug008CrashAfterPaidSaveBeforeGiveDeliversOnceOnRestartJoin(@TempDir Path tempDir)
            throws Exception {
        List<ItemStack> droppedWorldItems = new ArrayList<>();
        List<ItemStack> givenPlayerItems = new ArrayList<>();
        CurrencyService currency = noopCurrency();
        Fixture fx = createFixture(tempDir, currency, droppedWorldItems);
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000d03");
            ItemStack[] slots = new ItemStack[36];
            Map<NamespacedKey, Object> pdcStore = new LinkedHashMap<>();
            AtomicBoolean failSaveData = new AtomicBoolean(false);
            Player player =
                    fakePlayer(playerId, fx.world(), givenPlayerItems, slots, pdcStore, failSaveData);
            DeathEscrowStore.SyncPersistence hook =
                    (yaml, target) -> {
                        yaml.save(target);
                        return true;
                    };
            DeathEscrowStore.ItemCodec itemCodec = stubItemCodec();
            DeathEscrowStore store = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathEscrow created =
                    store.create(
                            player,
                            new Location(fx.world(), 5, 64, 5),
                            List.of(new StubStack(Material.DIAMOND, 2), new StubStack(Material.GOLD_INGOT, 3)));
            assertNotNull(created);
            // Stage 1 committed OPEN -> PAID on disk, then process crashes BEFORE giveItems.
            assertTrue(store.markPaid(created, Set.of(0)));
            assertEquals(DeathEscrow.Status.PAID, created.status());
            assertTrue(store.openFor(playerId).isEmpty(), "PAID escrow must never reopen in GUI");

            // Restart: load PAID from disk and resume via DeathKeepListener#onJoin.
            DeathEscrowStore restartedStore = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            assertTrue(restartedStore.openFor(playerId).isEmpty());
            assertEquals(1, restartedStore.paidFor(playerId).size());
            DeathKeepService restartedService =
                    new DeathKeepService(fx.plugin(), restartedStore, new DeathKeepPricing(2, 100L, 0.8d));
            DeathKeepListener listener =
                    new DeathKeepListener(
                            fx.plugin(),
                            new DeathLocationStore(fx.plugin()),
                            restartedStore,
                            null,
                            restartedService);
            listener.onJoin(new PlayerJoinEvent(player, (net.kyori.adventure.text.Component) null));
            listener.onWorldSave(new WorldSaveEvent(fx.world()));

            assertEquals(1, givenPlayerItems.size());
            assertEquals(Material.DIAMOND, slots[0].getType());
            assertEquals(2, slots[0].getAmount());
            assertEquals(1, droppedWorldItems.size());
            assertEquals(Material.GOLD_INGOT, droppedWorldItems.get(0).getType());
            assertTrue(restartedStore.paidFor(playerId).isEmpty());
            assertTrue(DeathKeepService.hasDeliveryToken(player, created.deliveryToken(0)));

            // Second restart confirms CLOSED cleanup persisted (no duplicate on re-login).
            DeathEscrowStore secondRestart = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            assertTrue(secondRestart.paidFor(playerId).isEmpty());
            assertTrue(secondRestart.openFor(playerId).isEmpty());
        } finally {
            fx.restore();
        }
    }

    @Test
    void bug008CrashAfterGiveAndSaveDataBeforeClosedSavePreventsDuplicateDelivery(
            @TempDir Path tempDir) throws Exception {
        AtomicBoolean failCloseSave = new AtomicBoolean(false);
        List<ItemStack> droppedWorldItems = new ArrayList<>();
        List<ItemStack> givenPlayerItems = new ArrayList<>();
        Fixture fx = createFixture(tempDir, noopCurrency(), droppedWorldItems);
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000d04");
            ItemStack[] slots = new ItemStack[36];
            Map<NamespacedKey, Object> pdcStore = new LinkedHashMap<>();
            AtomicBoolean failSaveData = new AtomicBoolean(false);
            Player player =
                    fakePlayer(playerId, fx.world(), givenPlayerItems, slots, pdcStore, failSaveData);
            DeathEscrowStore.SyncPersistence hook =
                    (yaml, target) -> {
                        var sec = yaml.getConfigurationSection("escrows");
                        boolean removingEscrows = sec == null || sec.getKeys(false).isEmpty();
                        if (failCloseSave.get() && removingEscrows) {
                            return false;
                        }
                        yaml.save(target);
                        return true;
                    };
            DeathEscrowStore.ItemCodec itemCodec = stubItemCodec();
            DeathEscrowStore store = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepService service =
                    new DeathKeepService(fx.plugin(), store, new DeathKeepPricing(2, 100L, 0.8d));
            DeathEscrow created =
                    store.create(
                            player,
                            new Location(fx.world(), 7, 64, 7),
                            List.of(new StubStack(Material.DIAMOND, 2), new StubStack(Material.EMERALD, 1)));
            assertNotNull(created);
            assertTrue(store.markPaid(created, Set.of(0)));

            // First verify saveData() failure rolls back both inventory and PDC token.
            failSaveData.set(true);
            service.deliverPaid(created, player, new Location(fx.world(), 7, 64, 7));
            assertNull(slots[0], "saveData failure must roll back inventory");
            assertFalse(DeathKeepService.hasDeliveryToken(player, created.deliveryToken(0)));
            assertEquals(DeathEscrow.Status.PAID, created.status());
            givenPlayerItems.clear();

            // Now saveData() succeeds and records PDC token, but final CLOSED YAML save fails.
            failSaveData.set(false);
            failCloseSave.set(true);
            service.deliverPaid(created, player, new Location(fx.world(), 7, 64, 7));
            service.onWorldSaved("world");
            assertEquals(Material.DIAMOND, slots[0].getType());
            assertEquals(1, givenPlayerItems.size());
            assertTrue(DeathKeepService.hasDeliveryToken(player, created.deliveryToken(0)));
            assertEquals(DeathEscrow.Status.PAID, created.status());

            // Restart: disk still has PAID, but player PDC already holds the token -> zero duplicate.
            failCloseSave.set(false);
            DeathEscrowStore restartedStore = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            assertEquals(1, restartedStore.paidFor(playerId).size());
            DeathKeepService restartedService =
                    new DeathKeepService(fx.plugin(), restartedStore, new DeathKeepPricing(2, 100L, 0.8d));
            restartedService.resumePendingDeliveries(player);

            assertEquals(1, givenPlayerItems.size(), "PDC token must prevent duplicate addItem");
            assertNull(slots[1], "no second stack placed in inventory");
            assertEquals(1, droppedWorldItems.size());
            assertTrue(restartedStore.paidFor(playerId).isEmpty());
        } finally {
            fx.restore();
        }
    }

    private static final class DiskBackedDropWorld implements DeathKeepService.UnselectedDropPort {
        record DropEntity(ItemStack stack, Map<String, String> pdc) {}

        final String worldName;
        final AtomicBoolean worldLoaded = new AtomicBoolean(true);
        final AtomicInteger dropCalls = new AtomicInteger();
        final AtomicInteger worldSaveCalls = new AtomicInteger();
        final Set<String> failingTokens = new LinkedHashSet<>();
        List<DropEntity> liveEntities = new ArrayList<>();
        List<DropEntity> diskEntities = new ArrayList<>();

        DiskBackedDropWorld(String worldName) {
            this.worldName = worldName;
        }

        void commitWorldSave(DeathKeepService... services) {
            diskEntities = copyEntities(liveEntities);
            for (DeathKeepService svc : services) {
                if (svc != null) {
                    svc.onWorldSaved(worldName);
                }
            }
        }

        void commitPartialWorldSave(Set<String> tokensToPersist, DeathKeepService... services) {
            List<DropEntity> partial = new ArrayList<>();
            for (DropEntity entity : liveEntities) {
                String tok = entity.pdc().get("fugu_player_ux:escrow_drop_token");
                if (tok != null && tokensToPersist.contains(tok)) {
                    partial.add(new DropEntity(entity.stack().clone(), new LinkedHashMap<>(entity.pdc())));
                }
            }
            diskEntities = partial;
            liveEntities = copyEntities(partial);
            for (DeathKeepService svc : services) {
                if (svc != null) {
                    svc.onWorldSaved(worldName);
                }
            }
        }

        void simulateCrashRestart() {
            liveEntities = copyEntities(diskEntities);
        }

        private static List<DropEntity> copyEntities(List<DropEntity> src) {
            List<DropEntity> copy = new ArrayList<>(src.size());
            for (DropEntity e : src) {
                copy.add(new DropEntity(e.stack().clone(), new LinkedHashMap<>(e.pdc())));
            }
            return copy;
        }

        @Override
        public boolean canDropAt(DeathEscrow escrow, Location fallbackDropLoc) {
            return worldLoaded.get();
        }

        @Override
        public String resolveWorldName(DeathEscrow escrow, Location fallbackDropLoc) {
            return worldLoaded.get() ? worldName : null;
        }

        @Override
        public Set<String> findDroppedTokens(
                DeathEscrow escrow, Location fallbackDropLoc, Set<String> expectedTokens) {
            if (!worldLoaded.get() || expectedTokens == null || expectedTokens.isEmpty()) {
                return Set.of();
            }
            Set<String> found = new LinkedHashSet<>();
            for (DropEntity entity : liveEntities) {
                String tok = entity.pdc().get("fugu_player_ux:escrow_drop_token");
                if (tok != null && expectedTokens.contains(tok)) {
                    found.add(tok);
                }
            }
            return found;
        }

        @Override
        public boolean dropWithToken(
                DeathEscrow escrow, Location fallbackDropLoc, String token, ItemStack stack) {
            if (!worldLoaded.get() || failingTokens.contains(token)) {
                return false;
            }
            dropCalls.incrementAndGet();
            Map<String, String> pdc = new LinkedHashMap<>();
            pdc.put("fugu_player_ux:escrow_drop_token", token);
            liveEntities.add(new DropEntity(stack.clone(), pdc));
            return true;
        }
    }

    @Test
    void bug008UnselectedDropWorldSaveBarrierAndEntityPdcZeroLossZeroDuplicate(
            @TempDir Path tempDir) throws Exception {
        AtomicBoolean failUnselectedSave = new AtomicBoolean(false);
        List<ItemStack> droppedWorldItems = new ArrayList<>();
        List<ItemStack> givenPlayerItems = new ArrayList<>();
        Fixture fx = createFixture(tempDir, noopCurrency(), droppedWorldItems);
        DiskBackedDropWorld worldHarness = new DiskBackedDropWorld("world");
        World controllableWorld =
                proxy(
                        World.class,
                        (p, m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "world";
                                    case "save" -> {
                                        worldHarness.worldSaveCalls.incrementAndGet();
                                        worldHarness.diskEntities =
                                                DiskBackedDropWorld.copyEntities(
                                                        worldHarness.liveEntities);
                                        yield null;
                                    }
                                    default -> null;
                                });
        Server originalServer = Bukkit.getServer();
        Server worldAwareServer =
                proxy(
                        Server.class,
                        (p, m, a) -> {
                            if ("getWorld".equals(m.getName())
                                    && a.length == 1
                                    && "world".equals(a[0])) {
                                return worldHarness.worldLoaded.get() ? controllableWorld : null;
                            }
                            try {
                                return m.invoke(originalServer, a);
                            } catch (Exception ex) {
                                throw new IllegalStateException(ex);
                            }
                        });
        setBukkitServer(worldAwareServer);
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000d05");
            ItemStack[] slots = new ItemStack[36];
            Map<NamespacedKey, Object> pdcStore = new LinkedHashMap<>();
            Player player =
                    fakePlayer(
                            playerId,
                            controllableWorld,
                            givenPlayerItems,
                            slots,
                            pdcStore,
                            new AtomicBoolean(false));
            DeathEscrowStore.SyncPersistence hook =
                    (yaml, target) -> {
                        if (failUnselectedSave.get() && hasUnselectedDroppedEscrow(yaml)) {
                            return false;
                        }
                        yaml.save(target);
                        return true;
                    };
            DeathEscrowStore.ItemCodec itemCodec = stubItemCodec();
            DeathKeepPricing pricing = new DeathKeepPricing(2, 100L, 0.8d);
            Location deathLoc = new Location(controllableWorld, 9, 64, 9);

            // Case 1: Crash AFTER drop BEFORE WorldSaveEvent -> zero loss, replays once, closes after WorldSaveEvent.
            DeathEscrowStore store1 = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepService service1 = new DeathKeepService(fx.plugin(), store1, pricing, worldHarness);
            DeathEscrow e1 =
                    store1.create(
                            player,
                            deathLoc,
                            List.of(new StubStack(Material.DIAMOND, 2), new StubStack(Material.GOLD_INGOT, 3)));
            assertNotNull(e1);
            assertTrue(store1.markPaid(e1, Set.of(0)));

            service1.deliverPaid(e1, player, deathLoc);
            assertEquals(1, worldHarness.liveEntities.size());
            assertTrue(worldHarness.diskEntities.isEmpty(), "disk must remain empty before WorldSaveEvent");
            assertEquals(1, worldHarness.dropCalls.get());
            assertFalse(e1.isUnselectedDropped(), "must NOT mark unselectedDropped before WorldSaveEvent");
            assertEquals(DeathEscrow.Status.PAID, e1.status());

            // Repeated sweep/deliver before WorldSaveEvent must not re-drop.
            service1.deliverPaid(e1, player, deathLoc);
            assertEquals(1, worldHarness.dropCalls.get());

            // Hard crash before WorldSaveEvent wipes live entities.
            worldHarness.simulateCrashRestart();
            assertTrue(worldHarness.liveEntities.isEmpty());

            DeathEscrowStore restarted1 = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepService restartedSvc1 =
                    new DeathKeepService(fx.plugin(), restarted1, pricing, worldHarness);
            restartedSvc1.resumePendingDeliveries(player);
            assertEquals(1, worldHarness.liveEntities.size(), "restarted service must replay lost drop");
            assertEquals(2, worldHarness.dropCalls.get());
            assertEquals(1, restarted1.paidFor(playerId).size());

            worldHarness.commitWorldSave(restartedSvc1);
            assertEquals(1, worldHarness.diskEntities.size());
            assertEquals(Material.GOLD_INGOT, worldHarness.diskEntities.get(0).stack().getType());
            assertTrue(restarted1.paidFor(playerId).isEmpty(), "CLOSED after WorldSaveEvent");

            // Case 2: WorldSaveEvent commits disk entity+PDC, then unselected-dropped=true save fails & crashes.
            worldHarness.liveEntities.clear();
            worldHarness.diskEntities.clear();
            worldHarness.dropCalls.set(0);
            DeathEscrowStore store2 = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepService service2 = new DeathKeepService(fx.plugin(), store2, pricing, worldHarness);
            DeathEscrow e2 =
                    store2.create(
                            player,
                            deathLoc,
                            List.of(new StubStack(Material.DIAMOND, 2), new StubStack(Material.GOLD_INGOT, 3)));
            assertNotNull(e2);
            assertTrue(store2.markPaid(e2, Set.of(0)));

            service2.deliverPaid(e2, player, deathLoc);
            assertEquals(1, worldHarness.dropCalls.get());
            failUnselectedSave.set(true);
            worldHarness.commitWorldSave(service2);
            assertEquals(1, worldHarness.diskEntities.size(), "entity+PDC is durable on disk");
            assertFalse(e2.isUnselectedDropped(), "flag save failure reverted");
            assertEquals(DeathEscrow.Status.PAID, e2.status());

            worldHarness.simulateCrashRestart();
            failUnselectedSave.set(false);
            DeathEscrowStore restarted2 = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepService restartedSvc2 =
                    new DeathKeepService(fx.plugin(), restarted2, pricing, worldHarness);
            restartedSvc2.resumePendingDeliveries(player);

            assertEquals(1, worldHarness.dropCalls.get(), "entity PDC token must prevent re-drop (0 duplicates)");
            assertEquals(1, worldHarness.diskEntities.size());
            assertTrue(restarted2.paidFor(playerId).isEmpty());

            // Case 3: Shutdown flush with world==null must NOT advance epoch or complete PAID.
            worldHarness.liveEntities.clear();
            worldHarness.diskEntities.clear();
            worldHarness.dropCalls.set(0);
            worldHarness.worldSaveCalls.set(0);
            DeathEscrowStore store3 = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepService service3 = new DeathKeepService(fx.plugin(), store3, pricing, worldHarness);
            DeathEscrow e3 =
                    store3.create(
                            player,
                            deathLoc,
                            List.of(new StubStack(Material.DIAMOND, 2), new StubStack(Material.GOLD_INGOT, 3)));
            assertNotNull(e3);
            assertTrue(store3.markPaid(e3, Set.of(0)));

            service3.deliverPaid(e3, player, deathLoc);
            assertEquals(0L, service3.currentWorldSaveEpoch("world"));
            worldHarness.worldLoaded.set(false);
            service3.flushStagedUnselectedWorldsOnShutdown();
            assertEquals(0, worldHarness.worldSaveCalls.get());
            assertEquals(0L, service3.currentWorldSaveEpoch("world"), "null world must NOT advance epoch");
            assertFalse(e3.isUnselectedDropped());
            assertEquals(DeathEscrow.Status.PAID, e3.status());
            assertEquals(1, store3.paidFor(playerId).size());
            assertTrue(worldHarness.diskEntities.isEmpty());
        } finally {
            fx.restore();
        }
    }

    @Test
    void bug008PaidSaveFailureAndUnresolvedRefundBlocksNewChargeUntilSweepRefundSucceeds(
            @TempDir Path tempDir) throws Exception {
        AtomicBoolean failPreAttemptSave = new AtomicBoolean(false);
        AtomicBoolean failPaidSave = new AtomicBoolean(false);
        AtomicBoolean failRefund = new AtomicBoolean(true);
        List<String> chargeIdems = new ArrayList<>();
        List<String> refundIdems = new ArrayList<>();
        List<ItemStack> droppedWorldItems = new ArrayList<>();
        List<ItemStack> givenPlayerItems = new ArrayList<>();

        CurrencyService currency =
                new CurrencyService() {
                    @Override
                    public BalanceResult getBalance(BalanceRequest request) {
                        return BalanceResult.error(FuguErrorCode.OK);
                    }

                    @Override
                    public PostingResult postSourceReward(PostingRequest request) {
                        return PostingResult.committed(new OperationId("src"), false);
                    }

                    @Override
                    public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
                        chargeIdems.add(request.idempotencyKey().value());
                        return CompletableFuture.completedFuture(
                                PostingResult.held(new OperationId("hold-" + chargeIdems.size()), false));
                    }

                    @Override
                    public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
                        return CompletableFuture.completedFuture(
                                PostingResult.committed(request.holdOperationId(), false));
                    }

                    @Override
                    public CompletableFuture<PostingResult> transferAsync(TransferRequest request) {
                        refundIdems.add(request.idempotencyKey().value());
                        if (failRefund.get()) {
                            return CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
                        }
                        return CompletableFuture.completedFuture(
                                PostingResult.committed(new OperationId("ref-" + refundIdems.size()), false));
                    }
                };

        Fixture fx = createFixture(tempDir, currency, droppedWorldItems);
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000d06");
            Player player = fakePlayer(playerId, fx.world(), givenPlayerItems);
            Location deathLoc = new Location(fx.world(), 12, 64, 12);
            DeathEscrowStore.SyncPersistence hook =
                    (yaml, target) -> {
                        if (failPreAttemptSave.get()) {
                            return false;
                        }
                        if (failPaidSave.get() && hasPaidEscrow(yaml)) {
                            return false;
                        }
                        yaml.save(target);
                        return true;
                    };
            DeathEscrowStore.ItemCodec itemCodec = stubItemCodec();
            DeathEscrowStore store = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepPricing pricing = new DeathKeepPricing(2, 100L, 0.8d);
            DeathKeepService service = new DeathKeepService(fx.plugin(), store, pricing);

            DeathEscrow created =
                    store.create(
                            player,
                            deathLoc,
                            List.of(new StubStack(Material.DIAMOND, 2), new StubStack(Material.GOLD_INGOT, 3)));
            assertNotNull(created);
            assertTrue(created.toggleSelected(0));

            // Pre-charge pendingAttempt save failure must abort BEFORE calling Core chargeAsync.
            failPreAttemptSave.set(true);
            assertFalse(service.beginPay(player, created));
            assertTrue(chargeIdems.isEmpty(), "Core chargeAsync must not run when pre-attempt save fails");
            assertFalse(created.hasPendingAttempt());
            failPreAttemptSave.set(false);

            // Pre-attempt save succeeds -> chargeAsync succeeds -> markPaid fails -> refundAsync fails -> crash.
            failPaidSave.set(true);
            failRefund.set(true);
            assertTrue(service.beginPay(player, created));
            assertEquals(1, chargeIdems.size());
            assertEquals(1, refundIdems.size());
            assertEquals(DeathEscrow.Status.OPEN, created.status());
            assertTrue(created.hasPendingAttempt(), "pendingAttempt must remain while refund is unresolved");
            assertTrue(store.hasPendingRefund(created.escrowId()));
            String attemptIdem = created.pendingAttemptIdem();
            assertNotNull(attemptIdem);
            assertEquals("deathkeep-" + playerId + "-" + attemptIdem, chargeIdems.get(0));
            assertEquals("refund-deathkeep-" + playerId + "-" + attemptIdem, refundIdems.get(0));

            // Restart from disk while refund is still unresolved: any new charge / different idem is rejected.
            failPaidSave.set(false);
            DeathEscrowStore restartedStore = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepService restartedService = new DeathKeepService(fx.plugin(), restartedStore, pricing);
            DeathEscrow reloaded = restartedStore.openFor(playerId).orElseThrow();
            assertTrue(reloaded.hasPendingAttempt());
            assertEquals(attemptIdem, reloaded.pendingAttemptIdem());
            assertTrue(restartedStore.hasPendingRefund(reloaded.escrowId()));

            assertTrue(reloaded.toggleSelected(1));
            assertFalse(
                    restartedService.beginPay(player, reloaded),
                    "must reject re-charge while durable refund is pending");
            assertEquals(1, chargeIdems.size(), "must never issue another charge idem before refund completes");

            // Sweep retry while Core still fails -> keeps pendingAttempt & retries same idem.
            restartedService.sweepPendingDeliveries();
            assertEquals(2, refundIdems.size());
            assertEquals(refundIdems.get(0), refundIdems.get(1));
            assertTrue(reloaded.hasPendingAttempt());
            assertTrue(restartedStore.hasPendingRefund(reloaded.escrowId()));

            // Sweep retry succeeds once -> removes durable refund AND clears pendingAttempt.
            failRefund.set(false);
            restartedService.sweepPendingDeliveries();
            assertEquals(3, refundIdems.size());
            assertEquals(refundIdems.get(0), refundIdems.get(2));
            assertFalse(reloaded.hasPendingAttempt(), "pendingAttempt must clear only after refund succeeds");
            assertFalse(restartedStore.hasPendingRefund(reloaded.escrowId()));

            // Second restart confirms OPEN escrow is clean and safely purchasable again.
            DeathEscrowStore afterRefundStore = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepService afterRefundService = new DeathKeepService(fx.plugin(), afterRefundStore, pricing);
            DeathEscrow clean = afterRefundStore.openFor(playerId).orElseThrow();
            assertFalse(clean.hasPendingAttempt());
            assertFalse(afterRefundStore.hasPendingRefund(clean.escrowId()));
            assertTrue(clean.toggleSelected(0));
            assertTrue(afterRefundService.beginPay(player, clean));
            assertEquals(2, chargeIdems.size());
            assertEquals(1, givenPlayerItems.size());
            assertEquals(1, droppedWorldItems.size());
            assertTrue(afterRefundStore.openFor(playerId).isEmpty());
        } finally {
            fx.restore();
        }
    }

    @Test
    void bug008OutcomeUnknownPreservesPendingAttemptAndReplaysSameIdemUntilChargedOrRejected(
            @TempDir Path tempDir) throws Exception {
        AtomicInteger holdMode = new AtomicInteger(0); // 0=OK, 1=VALIDATION_FAILED, 2=MAINTENANCE_REQUIRED
        AtomicInteger captureMode = new AtomicInteger(1); // 0=OK, 1=exception, 2=COMMIT_UNKNOWN
        List<String> holdIdems = new ArrayList<>();
        List<String> captureOpIds = new ArrayList<>();
        List<ItemStack> droppedWorldItems = new ArrayList<>();
        List<ItemStack> givenPlayerItems = new ArrayList<>();

        CurrencyService currency =
                new CurrencyService() {
                    @Override
                    public BalanceResult getBalance(BalanceRequest request) {
                        return BalanceResult.error(FuguErrorCode.OK);
                    }

                    @Override
                    public PostingResult postSourceReward(PostingRequest request) {
                        return PostingResult.committed(new OperationId("src"), false);
                    }

                    @Override
                    public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
                        holdIdems.add(request.idempotencyKey().value());
                        return switch (holdMode.get()) {
                            case 1 -> CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
                            case 2 -> CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.MAINTENANCE_REQUIRED));
                            default -> CompletableFuture.completedFuture(
                                    PostingResult.held(new OperationId("hold-" + holdIdems.size()), false));
                        };
                    }

                    @Override
                    public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
                        captureOpIds.add(request.holdOperationId().value());
                        return switch (captureMode.get()) {
                            case 1 -> CompletableFuture.failedFuture(new RuntimeException("timeout"));
                            case 2 -> CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN));
                            default -> CompletableFuture.completedFuture(
                                    PostingResult.committed(request.holdOperationId(), false));
                        };
                    }
                };

        Fixture fx = createFixture(tempDir, currency, droppedWorldItems);
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000d07");
            Player player = fakePlayer(playerId, fx.world(), givenPlayerItems);
            Location deathLoc = new Location(fx.world(), 15, 64, 15);
            DeathEscrowStore.SyncPersistence hook =
                    (yaml, target) -> {
                        yaml.save(target);
                        return true;
                    };
            DeathEscrowStore.ItemCodec itemCodec = stubItemCodec();
            DeathKeepPricing pricing = new DeathKeepPricing(2, 100L, 0.8d);
            DeathEscrowStore store = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepService service = new DeathKeepService(fx.plugin(), store, pricing);

            // Direct EconomyClient tri-state classification check.
            List<EconomyClient.ChargeOutcome> directOutcomes = new ArrayList<>();
            captureMode.set(2);
            fx.plugin()
                    .economy()
                    .chargeWithOutcomeAsync(
                            playerId, fx.plugin().treasuryUuid(), 100L, "deathkeep", "probe-1", directOutcomes::add);
            assertEquals(List.of(EconomyClient.ChargeOutcome.OUTCOME_UNKNOWN), directOutcomes);

            // 1) capture exception -> OUTCOME_UNKNOWN -> pendingAttempt MUST stay on disk.
            holdIdems.clear();
            captureMode.set(1);
            DeathEscrow created =
                    store.create(
                            player,
                            deathLoc,
                            List.of(new StubStack(Material.DIAMOND, 2), new StubStack(Material.GOLD_INGOT, 3)));
            assertNotNull(created);
            assertTrue(created.toggleSelected(0));
            assertTrue(service.beginPay(player, created));
            assertEquals(1, holdIdems.size());
            assertEquals(DeathEscrow.Status.OPEN, created.status());
            assertTrue(created.hasPendingAttempt(), "OUTCOME_UNKNOWN must never clear pendingAttempt");
            String attemptIdem = created.pendingAttemptIdem();

            // Restart: different selection / different idem MUST be rejected while pendingAttempt remains.
            DeathEscrowStore restarted = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepService restartedService = new DeathKeepService(fx.plugin(), restarted, pricing);
            DeathEscrow reloaded = restarted.openFor(playerId).orElseThrow();
            assertTrue(reloaded.hasPendingAttempt());
            assertEquals(attemptIdem, reloaded.pendingAttemptIdem());
            assertTrue(reloaded.toggleSelected(1));
            assertFalse(
                    restartedService.beginPay(player, reloaded),
                    "different selection must be rejected while pendingAttempt is unresolved");
            assertEquals(1, holdIdems.size());

            // Replay with identical selection & identical deterministic idem -> Core returns OK -> PAID once.
            captureMode.set(0);
            reloaded.clearSelection();
            assertTrue(reloaded.toggleSelected(0));
            assertTrue(restartedService.beginPay(player, reloaded));
            assertEquals(2, holdIdems.size());
            assertEquals(holdIdems.get(0), holdIdems.get(1), "retry must reuse identical deterministic idem");
            assertEquals(DeathEscrow.Status.PAID, reloaded.status());
            assertFalse(reloaded.hasPendingAttempt());
            assertEquals(1, givenPlayerItems.size());
            restartedService.onWorldSaved("world");
            assertTrue(restarted.paidFor(playerId).isEmpty());

            // 2) MAINTENANCE_REQUIRED preserves attempt, while DEFINITELY_REJECTED (VALIDATION_FAILED) clears it.
            holdIdems.clear();
            DeathEscrow escrow2 =
                    restarted.create(
                            player,
                            deathLoc,
                            List.of(new StubStack(Material.DIAMOND, 2), new StubStack(Material.GOLD_INGOT, 3)));
            assertNotNull(escrow2);
            assertTrue(escrow2.toggleSelected(0));
            holdMode.set(2); // MAINTENANCE_REQUIRED -> OUTCOME_UNKNOWN
            assertTrue(restartedService.beginPay(player, escrow2));
            assertEquals(1, holdIdems.size());
            assertTrue(escrow2.hasPendingAttempt(), "MAINTENANCE_REQUIRED must preserve pendingAttempt");

            holdMode.set(1); // VALIDATION_FAILED -> DEFINITELY_REJECTED
            restartedService.sweepPendingDeliveries();
            assertEquals(2, holdIdems.size());
            assertEquals(holdIdems.get(0), holdIdems.get(1));
            assertFalse(escrow2.hasPendingAttempt(), "DEFINITELY_REJECTED must clear pendingAttempt");

            // After definite rejection, player can change selection and pay with a fresh attempt.
            holdMode.set(0);
            captureMode.set(0);
            escrow2.clearSelection();
            assertTrue(escrow2.toggleSelected(1));
            assertTrue(restartedService.beginPay(player, escrow2));
            assertEquals(3, holdIdems.size());
            assertEquals(DeathEscrow.Status.PAID, escrow2.status());
            restartedService.onWorldSaved("world");
            assertTrue(restarted.paidFor(playerId).isEmpty());
        } finally {
            fx.restore();
        }
    }

    @Test
    void bug008BukkitUnselectedDropPortRejectsNullEntityAndNullPdcWithCleanup(
            @TempDir Path tempDir) throws Exception {
        List<ItemStack> droppedWorldItems = new ArrayList<>();
        List<ItemStack> givenPlayerItems = new ArrayList<>();
        Fixture fx = createFixture(tempDir, noopCurrency(), droppedWorldItems);
        AtomicBoolean returnNullEntity = new AtomicBoolean(true);
        AtomicBoolean returnNullPdc = new AtomicBoolean(false);
        AtomicInteger removeCalls = new AtomicInteger();
        List<Item> entities = new ArrayList<>();
        World specialWorld =
                proxy(
                        World.class,
                        (p, m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "world";
                                    case "getEntitiesByClass" -> entities;
                                    case "dropItemNaturally" -> {
                                        if (returnNullEntity.get()) {
                                            yield null;
                                        }
                                        Item item =
                                                proxy(
                                                        Item.class,
                                                        (ip, im, ia) ->
                                                                switch (im.getName()) {
                                                                    case "getPersistentDataContainer" ->
                                                                            returnNullPdc.get() ? null : null;
                                                                    case "remove" -> {
                                                                        removeCalls.incrementAndGet();
                                                                        entities.remove(ip);
                                                                        yield null;
                                                                    }
                                                                    case "isDead" -> false;
                                                                    default -> null;
                                                                });
                                        entities.add(item);
                                        yield item;
                                    }
                                    default -> null;
                                });
        Server originalServer = Bukkit.getServer();
        Server specialServer =
                proxy(
                        Server.class,
                        (p, m, a) -> {
                            if ("getWorld".equals(m.getName())
                                    && a.length == 1
                                    && "world".equals(a[0])) {
                                return specialWorld;
                            }
                            try {
                                return m.invoke(originalServer, a);
                            } catch (Exception ex) {
                                throw new IllegalStateException(ex);
                            }
                        });
        setBukkitServer(specialServer);
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000d08");
            Player player = fakePlayer(playerId, specialWorld, givenPlayerItems);
            DeathEscrowStore store = new DeathEscrowStore(fx.plugin(), (yaml, target) -> {
                yaml.save(target);
                return true;
            }, stubItemCodec());
            DeathKeepService service =
                    new DeathKeepService(fx.plugin(), store, new DeathKeepPricing(2, 100L, 0.8d));
            Location loc = new Location(specialWorld, 4, 64, 4);
            DeathEscrow escrow =
                    store.create(
                            player,
                            loc,
                            List.of(new StubStack(Material.DIAMOND, 1), new StubStack(Material.GOLD_INGOT, 2)));
            assertNotNull(escrow);
            assertTrue(store.markPaid(escrow, Set.of(0)));

            // Case 1: dropSingleItemSync returns null -> dropWithToken=false, not staged, stays PAID.
            returnNullEntity.set(true);
            assertFalse(service.dropPort().dropWithToken(
                    escrow, loc, escrow.deliveryToken(1), new StubStack(Material.GOLD_INGOT, 2)));
            service.deliverPaid(escrow, player, loc);
            assertFalse(service.isStagedUnselectedDrop(escrow.escrowId()));
            service.onWorldSaved("world");
            assertFalse(escrow.isUnselectedDropped());
            assertEquals(DeathEscrow.Status.PAID, escrow.status());

            // Case 2: Item#getPersistentDataContainer() returns null -> remove() cleans orphan entity, returns false, stays PAID.
            returnNullEntity.set(false);
            returnNullPdc.set(true);
            assertFalse(service.dropPort().dropWithToken(
                    escrow, loc, escrow.deliveryToken(1), new StubStack(Material.GOLD_INGOT, 2)));
            assertEquals(1, removeCalls.get(), "untagged orphan entity must be removed");
            assertTrue(entities.isEmpty());

            service.deliverPaid(escrow, player, loc);
            assertEquals(2, removeCalls.get());
            assertFalse(service.isStagedUnselectedDrop(escrow.escrowId()));
            service.onWorldSaved("world");
            assertFalse(escrow.isUnselectedDropped());
            assertEquals(DeathEscrow.Status.PAID, escrow.status());
        } finally {
            fx.restore();
        }
    }

    @Test
    void bug008PartialUnselectedDropAndMissingTokenOnWorldSaveRecoverWithoutLossOrDuplicate(
            @TempDir Path tempDir) throws Exception {
        List<ItemStack> droppedWorldItems = new ArrayList<>();
        List<ItemStack> givenPlayerItems = new ArrayList<>();
        Fixture fx = createFixture(tempDir, noopCurrency(), droppedWorldItems);
        DiskBackedDropWorld worldHarness = new DiskBackedDropWorld("world");
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000d09");
            ItemStack[] slots = new ItemStack[36];
            Map<NamespacedKey, Object> pdcStore = new LinkedHashMap<>();
            Player player =
                    fakePlayer(
                            playerId,
                            fx.world(),
                            givenPlayerItems,
                            slots,
                            pdcStore,
                            new AtomicBoolean(false));
            DeathEscrowStore.SyncPersistence hook =
                    (yaml, target) -> {
                        yaml.save(target);
                        return true;
                    };
            DeathEscrowStore.ItemCodec itemCodec = stubItemCodec();
            DeathKeepPricing pricing = new DeathKeepPricing(2, 100L, 0.8d);
            Location deathLoc = new Location(fx.world(), 11, 64, 11);

            // Case 3: 2 unselected items (indices 1, 2); 2nd drop fails -> not staged -> retry skips 1st and drops 2nd once.
            DeathEscrowStore store1 = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepService service1 = new DeathKeepService(fx.plugin(), store1, pricing, worldHarness);
            DeathEscrow e1 =
                    store1.create(
                            player,
                            deathLoc,
                            List.of(
                                    new StubStack(Material.DIAMOND, 1),
                                    new StubStack(Material.GOLD_INGOT, 2),
                                    new StubStack(Material.IRON_INGOT, 3)));
            assertNotNull(e1);
            assertTrue(store1.markPaid(e1, Set.of(0)));

            worldHarness.failingTokens.add(e1.deliveryToken(2));
            service1.deliverPaid(e1, player, deathLoc);
            assertEquals(1, worldHarness.dropCalls.get());
            assertEquals(1, worldHarness.liveEntities.size());
            assertFalse(service1.isStagedUnselectedDrop(e1.escrowId()), "partial drop must NOT stage");
            assertEquals(DeathEscrow.Status.PAID, e1.status());
            service1.onWorldSaved("world");
            assertFalse(e1.isUnselectedDropped());
            assertEquals(DeathEscrow.Status.PAID, e1.status());

            // Recover from partial failure -> skips index 1 via PDC, drops only index 2 once, then WorldSaveEvent closes.
            worldHarness.failingTokens.clear();
            service1.deliverPaid(e1, player, deathLoc);
            assertEquals(2, worldHarness.dropCalls.get(), "index 1 must be skipped, only index 2 dropped");
            assertEquals(2, worldHarness.liveEntities.size());
            assertTrue(service1.isStagedUnselectedDrop(e1.escrowId()));
            worldHarness.commitWorldSave(service1);
            assertEquals(2, worldHarness.diskEntities.size());
            assertEquals(Material.GOLD_INGOT, worldHarness.diskEntities.get(0).stack().getType());
            assertEquals(Material.IRON_INGOT, worldHarness.diskEntities.get(1).stack().getType());
            assertTrue(store1.paidFor(playerId).isEmpty());

            // Case 4: WorldSaveEvent fires with 1 token missing on disk -> must stay PAID, restart replays only missing item, next WorldSaveEvent closes.
            worldHarness.liveEntities.clear();
            worldHarness.diskEntities.clear();
            worldHarness.dropCalls.set(0);
            DeathEscrowStore store2 = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepService service2 = new DeathKeepService(fx.plugin(), store2, pricing, worldHarness);
            DeathEscrow e2 =
                    store2.create(
                            player,
                            deathLoc,
                            List.of(
                                    new StubStack(Material.DIAMOND, 1),
                                    new StubStack(Material.GOLD_INGOT, 2),
                                    new StubStack(Material.IRON_INGOT, 3)));
            assertNotNull(e2);
            assertTrue(store2.markPaid(e2, Set.of(0)));
            service2.deliverPaid(e2, player, deathLoc);
            assertEquals(2, worldHarness.dropCalls.get());
            assertTrue(service2.isStagedUnselectedDrop(e2.escrowId()));

            // WorldSaveEvent fires, but only index 1 entity is present on disk (index 2 missing).
            worldHarness.commitPartialWorldSave(Set.of(e2.deliveryToken(1)), service2);
            assertFalse(e2.isUnselectedDropped(), "missing token must block unselectedDropped=true");
            assertEquals(DeathEscrow.Status.PAID, e2.status());
            assertFalse(service2.isStagedUnselectedDrop(e2.escrowId()), "must unstage for retry");
            assertEquals(1, worldHarness.diskEntities.size());

            // Crash restart -> replays ONLY missing index 2 -> next WorldSaveEvent closes with exact 2 items.
            worldHarness.simulateCrashRestart();
            DeathEscrowStore restarted = new DeathEscrowStore(fx.plugin(), hook, itemCodec);
            DeathKeepService restartedService = new DeathKeepService(fx.plugin(), restarted, pricing, worldHarness);
            restartedService.resumePendingDeliveries(player);
            assertEquals(3, worldHarness.dropCalls.get(), "only missing index 2 may be re-dropped");
            assertEquals(2, worldHarness.liveEntities.size());

            worldHarness.commitWorldSave(restartedService);
            assertEquals(2, worldHarness.diskEntities.size());
            assertEquals(Material.GOLD_INGOT, worldHarness.diskEntities.get(0).stack().getType());
            assertEquals(Material.IRON_INGOT, worldHarness.diskEntities.get(1).stack().getType());
            assertTrue(restarted.paidFor(playerId).isEmpty());
        } finally {
            fx.restore();
        }
    }

    private static boolean hasPaidEscrow(YamlConfiguration yaml) {
        var sec = yaml.getConfigurationSection("escrows");
        if (sec == null) {
            return false;
        }
        for (String key : sec.getKeys(false)) {
            var entry = sec.getConfigurationSection(key);
            if (entry != null && "PAID".equals(entry.getString("status"))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasUnselectedDroppedEscrow(YamlConfiguration yaml) {
        var sec = yaml.getConfigurationSection("escrows");
        if (sec == null) {
            return false;
        }
        for (String key : sec.getKeys(false)) {
            var entry = sec.getConfigurationSection(key);
            if (entry != null && entry.getBoolean("unselected-dropped", false)) {
                return true;
            }
        }
        return false;
    }

    private static DeathEscrowStore.ItemCodec stubItemCodec() {
        return new DeathEscrowStore.ItemCodec() {
            @Override
            public byte[] encode(ItemStack stack) {
                return stack.serializeAsBytes();
            }

            @Override
            public ItemStack decode(byte[] bytes) {
                String[] parts = new String(bytes, StandardCharsets.UTF_8).split(":", 2);
                return new StubStack(Material.valueOf(parts[0]), Integer.parseInt(parts[1]));
            }
        };
    }

    private static CurrencyService noopCurrency() {
        return new CurrencyService() {
            @Override
            public BalanceResult getBalance(BalanceRequest request) {
                return BalanceResult.error(FuguErrorCode.OK);
            }

            @Override
            public PostingResult postSourceReward(PostingRequest request) {
                return PostingResult.committed(new OperationId("src"), false);
            }
        };
    }

    private record Fixture(FuguPlayerUxPlugin plugin, World world, Server previous) {
        void restore() {
            setBukkitServer(previous);
        }
    }

    private static Fixture createFixture(
            Path tempDir, CurrencyService currencyService, List<ItemStack> droppedItems)
            throws Exception {
        Logger logger = Logger.getLogger("PlayerUxSafetyRegressionTest");
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.OFF);

        List<Item> liveWorldItems = new ArrayList<>();
        World world =
                proxy(
                        World.class,
                        (p, m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "world";
                                    case "getEntitiesByClass" -> liveWorldItems;
                                    case "dropItemNaturally" -> {
                                        if (a.length >= 2 && a[1] instanceof ItemStack stack) {
                                            droppedItems.add(stack);
                                            Map<NamespacedKey, Object> entityPdc = new LinkedHashMap<>();
                                            PersistentDataContainer pdc =
                                                    proxy(
                                                            PersistentDataContainer.class,
                                                            (pp, pm, pa) ->
                                                                    switch (pm.getName()) {
                                                                        case "get" -> entityPdc.get(pa[0]);
                                                                        case "set" -> {
                                                                            entityPdc.put(
                                                                                    (NamespacedKey) pa[0], pa[2]);
                                                                            yield null;
                                                                        }
                                                                        case "remove" -> {
                                                                            entityPdc.remove(pa[0]);
                                                                            yield null;
                                                                        }
                                                                        case "has" -> entityPdc.containsKey(pa[0]);
                                                                        default -> null;
                                                                    });
                                            AtomicBoolean dead = new AtomicBoolean(false);
                                            Item item =
                                                    proxy(
                                                            Item.class,
                                                            (ip, im, ia) ->
                                                                    switch (im.getName()) {
                                                                        case "getPersistentDataContainer" -> pdc;
                                                                        case "isDead" -> dead.get();
                                                                        case "remove" -> {
                                                                            dead.set(true);
                                                                            liveWorldItems.remove(ip);
                                                                            yield null;
                                                                        }
                                                                        case "getItemStack" -> stack;
                                                                        default -> null;
                                                                    });
                                            liveWorldItems.add(item);
                                            yield item;
                                        }
                                        yield null;
                                    }
                                    default -> null;
                                });
        PluginManager pluginManager =
                proxy(
                        PluginManager.class,
                        (p, m, a) -> "getPlugin".equals(m.getName()) ? null : null);
        @SuppressWarnings("deprecation")
        UnsafeValues unsafe =
                proxy(
                        UnsafeValues.class,
                        (p, m, a) -> {
                            if ("deserializeItem".equals(m.getName())
                                    && a.length == 1
                                    && a[0] instanceof byte[] bytes) {
                                String[] parts =
                                        new String(bytes, StandardCharsets.UTF_8).split(":", 2);
                                return new StubStack(
                                        Material.valueOf(parts[0]), Integer.parseInt(parts[1]));
                            }
                            return null;
                        });

        ControlContext ctx = new ControlContext(new DeploymentId("dep-ux-test"), 1L);
        ControlPlaneService controlPlane =
                new ControlPlaneService() {
                    @Override
                    public AdoptResult adoptContract(AdoptRequest request) {
                        return AdoptResult.ok(ctx, CoreLocalState.ACTIVE);
                    }

                    @Override
                    public StatusResult status() {
                        return new StatusResult(
                                FuguErrorCode.OK, CoreLocalState.ACTIVE, Optional.of(ctx));
                    }
                };

        FuguPlayerUxPlugin plugin = allocate(FuguPlayerUxPlugin.class);
        ServicesManager services =
                proxy(
                        ServicesManager.class,
                        (p, m, a) -> {
                            if ("getRegistration".equals(m.getName()) && a.length == 1) {
                                if (a[0] == CurrencyService.class) {
                                    return new RegisteredServiceProvider<>(
                                            CurrencyService.class,
                                            currencyService,
                                            ServicePriority.Normal,
                                            plugin);
                                }
                                if (a[0] == ControlPlaneService.class) {
                                    return new RegisteredServiceProvider<>(
                                            ControlPlaneService.class,
                                            controlPlane,
                                            ServicePriority.Normal,
                                            plugin);
                                }
                            }
                            return null;
                        });
        Server server =
                proxy(
                        Server.class,
                        (p, m, a) ->
                                switch (m.getName()) {
                                    case "isPrimaryThread" -> true;
                                    case "getPluginManager" -> pluginManager;
                                    case "getServicesManager" -> services;
                                    case "getUnsafe" -> unsafe;
                                    case "getWorld" ->
                                            (a.length == 1 && "world".equals(a[0])) ? world : null;
                                    case "getLogger" -> logger;
                                    default -> null;
                                });
        Server previous = setBukkitServer(server);

        YamlConfiguration cfg = new YamlConfiguration();
        setField(JavaPlugin.class, plugin, "isEnabled", true);
        setField(JavaPlugin.class, plugin, "server", server);
        setField(JavaPlugin.class, plugin, "dataFolder", tempDir.toFile());
        setField(JavaPlugin.class, plugin, "newConfig", cfg);
        setField(JavaPlugin.class, plugin, "logger", logger);
        setField(FuguPlayerUxPlugin.class, plugin, "economy", new EconomyClient(plugin));
        return new Fixture(plugin, world, previous);
    }

    private static Player fakePlayer(UUID playerId, World world, List<ItemStack> addedItems) {
        return fakePlayer(
                playerId,
                world,
                addedItems,
                new ItemStack[36],
                new LinkedHashMap<>(),
                new AtomicBoolean(false));
    }

    private static Player fakePlayer(
            UUID playerId,
            World world,
            List<ItemStack> addedItems,
            ItemStack[] slots,
            Map<NamespacedKey, Object> pdcStore,
            AtomicBoolean failSaveData) {
        PlayerInventory inv =
                proxy(
                        PlayerInventory.class,
                        (p, m, a) ->
                                switch (m.getName()) {
                                    case "getItem" -> {
                                        int idx = (Integer) a[0];
                                        yield (idx >= 0 && idx < slots.length) ? slots[idx] : null;
                                    }
                                    case "setItem" -> {
                                        int idx = (Integer) a[0];
                                        if (idx >= 0 && idx < slots.length) {
                                            slots[idx] = (ItemStack) a[1];
                                        }
                                        yield null;
                                    }
                                    case "addItem" -> {
                                        LinkedHashMap<Integer, ItemStack> leftover = new LinkedHashMap<>();
                                        if (a.length == 1 && a[0] instanceof ItemStack[] stacks) {
                                            for (int i = 0; i < stacks.length; i++) {
                                                ItemStack s = stacks[i];
                                                int empty = -1;
                                                for (int j = 0; j < slots.length; j++) {
                                                    if (slots[j] == null || slots[j].isEmpty()) {
                                                        empty = j;
                                                        break;
                                                    }
                                                }
                                                if (empty >= 0) {
                                                    slots[empty] = s.clone();
                                                    addedItems.add(s);
                                                } else {
                                                    leftover.put(i, s);
                                                }
                                            }
                                        }
                                        yield leftover;
                                    }
                                    default -> null;
                                });
        PersistentDataContainer pdc =
                proxy(
                        PersistentDataContainer.class,
                        (p, m, a) ->
                                switch (m.getName()) {
                                    case "get" -> pdcStore.get(a[0]);
                                    case "set" -> {
                                        pdcStore.put((NamespacedKey) a[0], a[2]);
                                        yield null;
                                    }
                                    case "remove" -> {
                                        pdcStore.remove(a[0]);
                                        yield null;
                                    }
                                    case "has" -> pdcStore.containsKey(a[0]);
                                    default -> null;
                                });
        Location loc = new Location(world, 0, 64, 0);
        return proxy(
                Player.class,
                (p, m, a) ->
                        switch (m.getName()) {
                            case "getUniqueId" -> playerId;
                            case "isOnline" -> true;
                            case "getWorld" -> world;
                            case "getLocation" -> loc;
                            case "getInventory" -> inv;
                            case "getPersistentDataContainer" -> pdc;
                            case "saveData" -> {
                                if (failSaveData.get()) {
                                    throw new IllegalStateException("injected saveData failure");
                                }
                                yield null;
                            }
                            default -> null;
                        });
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(
            Class<T> type, ProxyHandler handler) {
        return (T)
                Proxy.newProxyInstance(
                        PlayerUxSafetyRegressionTest.class.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, args) -> {
                            if (method.getDeclaringClass() == Object.class) {
                                return switch (method.getName()) {
                                    case "toString" -> "Test" + type.getSimpleName();
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    case "equals" -> proxy == args[0];
                                    default -> null;
                                };
                            }
                            Object result =
                                    handler.invoke(proxy, method, args == null ? new Object[0] : args);
                            return result != null ? result : defaultValue(method.getReturnType());
                        });
    }

    @FunctionalInterface
    private interface ProxyHandler {
        Object invoke(Object proxy, Method method, Object[] args);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <T> T allocate(Class<T> type) throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field f = unsafeClass.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Object unsafe = f.get(null);
        Method alloc = unsafeClass.getMethod("allocateInstance", Class.class);
        return (T) alloc.invoke(unsafe, type);
    }

    private static void setField(Class<?> owner, Object target, String name, Object value)
            throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static Server setBukkitServer(Server server) {
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            Server prev = (Server) field.get(null);
            field.set(null, server);
            return prev;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Cannot update Bukkit.server", ex);
        }
    }
}
