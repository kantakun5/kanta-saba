package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.economy.PriceOracleService;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class DeathKeepUpgradeStoreTest {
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
    void configComputesDiscountTtlFreeSlotsAndCostsCorrectly() {
        DeathKeepUpgradeConfig config = DeathKeepUpgradeConfig.defaults();
        assertEquals(0.8d, config.effectiveKeepRate(0.8d, 0), 1e-9);
        assertEquals(0.3d, config.effectiveKeepRate(0.8d, 10), 1e-9);
        // Floor at min-rate-percent (10%) even if base rate is lower
        assertEquals(0.1d, config.effectiveKeepRate(0.2d, 10), 1e-9);

        long baseTtl = 48L * 3_600_000L;
        assertEquals(baseTtl, config.effectiveTtlMs(baseTtl, 0));
        assertEquals(288L * 3_600_000L, config.effectiveTtlMs(baseTtl, 10));

        assertEquals(0, config.freeSlotCount(0));
        assertEquals(10, config.freeSlotCount(10));

        assertEquals(50_000L, config.costForNextLevel(DeathKeepUpgradeType.DISCOUNT, 0));
        assertEquals(75_000L, config.costForNextLevel(DeathKeepUpgradeType.DISCOUNT, 1));
        assertEquals(0L, config.costForNextLevel(DeathKeepUpgradeType.DISCOUNT, 10));
        assertEquals(40_000L, config.costForNextLevel(DeathKeepUpgradeType.TTL, 0));
        assertEquals(150_000L, config.costForNextLevel(DeathKeepUpgradeType.FREE_SLOTS, 0));
    }

    @Test
    void atomicSaveCreatesBackupReloadsClampsMaxLevelAndRollsBackOnSaveFailure(@TempDir Path tempDir) {
        Path storePath = tempDir.resolve("deathkeep-upgrades.yml");
        Logger logger = Logger.getLogger("DeathKeepUpgradeStoreTest");
        logger.setLevel(Level.OFF);
        DeathKeepUpgradeConfig config = DeathKeepUpgradeConfig.defaults();

        DeathKeepUpgradeStore store = new DeathKeepUpgradeStore(storePath.toFile(), logger, config);
        UUID playerId = UUID.randomUUID();
        assertEquals(DeathKeepUpgradeProfile.EMPTY, store.get(playerId));

        assertTrue(store.incrementLevel(playerId, DeathKeepUpgradeType.DISCOUNT));
        assertTrue(Files.exists(storePath));
        assertFalse(Files.exists(tempDir.resolve("deathkeep-upgrades.yml.tmp")));

        // Second write creates .bak
        assertTrue(store.setLevel(playerId, DeathKeepUpgradeType.TTL, 5));
        assertTrue(store.setLevel(playerId, DeathKeepUpgradeType.FREE_SLOTS, 99));
        assertTrue(Files.exists(tempDir.resolve("deathkeep-upgrades.yml.bak")));

        DeathKeepUpgradeStore reloaded = new DeathKeepUpgradeStore(storePath.toFile(), logger, config);
        DeathKeepUpgradeProfile profile = reloaded.get(playerId);
        assertEquals(1, profile.discountLevel());
        assertEquals(5, profile.ttlLevel());
        assertEquals(10, profile.freeSlotsLevel());
        assertFalse(reloaded.incrementLevel(playerId, DeathKeepUpgradeType.FREE_SLOTS));

        // Save failure rollback keeps previous profile
        DeathKeepUpgradeStore failingStore = new DeathKeepUpgradeStore(
                storePath.toFile(), logger, config, (yaml, target) -> false);
        assertEquals(1, failingStore.get(playerId).discountLevel());
        assertFalse(failingStore.incrementLevel(playerId, DeathKeepUpgradeType.DISCOUNT));
        assertEquals(1, failingStore.get(playerId).discountLevel());
    }

    @Test
    void zeroCoinReclaimSucceedsSafelyWhenCoveredByFreeSlotsAndRejectsZeroOracleWithoutFreeSlots(
            @TempDir Path tempDir) throws Exception {
        AtomicInteger holdCalls = new AtomicInteger();
        AtomicBoolean oracleZero = new AtomicBoolean(false);
        List<ItemStack> droppedItems = new ArrayList<>();
        List<ItemStack> givenItems = new ArrayList<>();

        CurrencyService currency = new CurrencyService() {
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
                holdCalls.incrementAndGet();
                return CompletableFuture.completedFuture(PostingResult.held(new OperationId("h"), false));
            }
        };
        PriceOracleService oracle = proxy(PriceOracleService.class, (p, m, a) -> {
            if ("getQuote".equals(m.getName()) && a.length == 1 && a[0] instanceof String targetId) {
                return oracleZero.get()
                        ? Optional.of(new PriceOracleService.Quote(targetId, 0.0d, 1L, 0L, "test"))
                        : Optional.empty();
            }
            return null;
        });

        Fixture fx = createFixture(tempDir, currency, oracle, droppedItems);
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000e01");
            Player player = fakePlayer(playerId, fx.world(), givenItems);
            DeathEscrowStore escrowStore = new DeathEscrowStore(fx.plugin(), (yaml, target) -> {
                yaml.save(target);
                return true;
            }, stubItemCodec());
            DeathKeepUpgradeStore upgradeStore = new DeathKeepUpgradeStore(fx.plugin(), DeathKeepUpgradeConfig.defaults());
            DeathKeepPricing pricing = new DeathKeepPricing(2, 10_000L, 0.8d);
            DeathKeepService service = new DeathKeepService(fx.plugin(), escrowStore, pricing, upgradeStore);

            // Case 1: Oracle returns 0 and player has 0 free slots -> must REJECT (not free-reclaim!)
            oracleZero.set(true);
            DeathEscrow e1 = escrowStore.create(
                    player, new Location(fx.world(), 1, 64, 1), List.of(new StubStack(Material.DIRT, 1)));
            assertNotNull(e1);
            assertTrue(e1.toggleSelected(0));
            assertFalse(service.beginPay(player, e1));
            assertEquals(DeathEscrow.Status.OPEN, e1.status());
            assertEquals(0, holdCalls.get());
            assertTrue(givenItems.isEmpty());

            // Case 2: Player upgrades FREE_SLOTS to Lv.1 -> selecting 1 item is legitimately 0 coin -> OPEN -> PAID -> CLOSED!
            oracleZero.set(false);
            assertTrue(upgradeStore.setLevel(playerId, DeathKeepUpgradeType.FREE_SLOTS, 1));
            DeathEscrow e2 = escrowStore.create(
                    player,
                    new Location(fx.world(), 2, 64, 2),
                    List.of(new StubStack(Material.DIAMOND_SWORD, 1), new StubStack(Material.COBBLESTONE, 4)));
            assertNotNull(e2);
            // Creating e2 legitimately closed & dropped the still-open e1 (DIRT x1); reset before testing e2 drops.
            assertEquals(1, droppedItems.size());
            assertEquals(Material.DIRT, droppedItems.get(0).getType());
            droppedItems.clear();
            assertTrue(e2.toggleSelected(0));
            assertTrue(service.beginPay(player, e2));
            assertEquals(0, holdCalls.get(), "0-coin free-slot reclaim must skip economy charge");
            assertEquals(1, givenItems.size());
            assertEquals(Material.DIAMOND_SWORD, givenItems.get(0).getType());

            service.onWorldSaved("world");
            assertEquals(1, droppedItems.size());
            assertEquals(Material.COBBLESTONE, droppedItems.get(0).getType());
            assertTrue(escrowStore.openFor(playerId).isEmpty());
            assertTrue(escrowStore.paidFor(playerId).isEmpty());
        } finally {
            fx.restore();
        }
    }

    @Test
    void p103OracleZeroIsRejectedEvenWhenPlayerHasFreeSlotsLv5(@TempDir Path tempDir) throws Exception {
        AtomicInteger holdCalls = new AtomicInteger();
        List<ItemStack> droppedItems = new ArrayList<>();
        List<ItemStack> givenItems = new ArrayList<>();
        CurrencyService currency = new CurrencyService() {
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
                holdCalls.incrementAndGet();
                return CompletableFuture.completedFuture(PostingResult.held(new OperationId("h"), false));
            }
        };
        PriceOracleService oracle = proxy(PriceOracleService.class, (p, m, a) -> {
            if ("getQuote".equals(m.getName()) && a.length == 1 && a[0] instanceof String targetId) {
                return Optional.of(new PriceOracleService.Quote(targetId, 0.0d, 1L, 0L, "test"));
            }
            return null;
        });

        Fixture fx = createFixture(tempDir, currency, oracle, droppedItems);
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000e02");
            Player player = fakePlayer(playerId, fx.world(), givenItems);
            DeathEscrowStore escrowStore = new DeathEscrowStore(fx.plugin(), (yaml, target) -> {
                yaml.save(target);
                return true;
            }, stubItemCodec());
            DeathKeepUpgradeStore upgradeStore = new DeathKeepUpgradeStore(fx.plugin(), DeathKeepUpgradeConfig.defaults());
            assertTrue(upgradeStore.setLevel(playerId, DeathKeepUpgradeType.FREE_SLOTS, 5));
            DeathKeepPricing pricing = new DeathKeepPricing(2, 10_000L, 0.8d);
            DeathKeepService service = new DeathKeepService(fx.plugin(), escrowStore, pricing, upgradeStore);

            DeathEscrow escrow = escrowStore.create(
                    player, new Location(fx.world(), 3, 64, 3), List.of(new StubStack(Material.DIAMOND, 1)));
            assertNotNull(escrow);
            assertTrue(escrow.toggleSelected(0));

            DeathKeepPricing.ItemQuote iq = pricing.quoteItem(new StubStack(Material.DIAMOND, 1));
            assertFalse(iq.valid(), "Oracle price=0.0 must mark ItemQuote invalid");
            DeathKeepPricing.SelectionQuote sq = pricing.quoteSelection(
                    escrow.selectedItems(), upgradeStore.get(playerId));
            assertFalse(sq.valuationValid());
            assertFalse(sq.allCoveredByFreeSlots());

            assertFalse(service.beginPay(player, escrow));
            assertEquals(DeathEscrow.Status.OPEN, escrow.status());
            assertFalse(escrow.isSettled());
            assertEquals(0, holdCalls.get());
            assertTrue(givenItems.isEmpty());
            assertTrue(droppedItems.isEmpty());
        } finally {
            fx.restore();
        }
    }

    @Test
    void p202ZeroCoinMarkPaidFailureAllowsSameProcessRetry(@TempDir Path tempDir) throws Exception {
        AtomicBoolean failPaidSave = new AtomicBoolean(true);
        List<ItemStack> droppedItems = new ArrayList<>();
        List<ItemStack> givenItems = new ArrayList<>();
        CurrencyService currency = new CurrencyService() {
            @Override
            public BalanceResult getBalance(BalanceRequest request) {
                return BalanceResult.error(FuguErrorCode.OK);
            }

            @Override
            public PostingResult postSourceReward(PostingRequest request) {
                return PostingResult.committed(new OperationId("src"), false);
            }
        };
        PriceOracleService oracle = proxy(PriceOracleService.class, (p, m, a) -> Optional.empty());
        Fixture fx = createFixture(tempDir, currency, oracle, droppedItems);
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000e03");
            Player player = fakePlayer(playerId, fx.world(), givenItems);
            DeathEscrowStore.SyncPersistence hook = (yaml, target) -> {
                var sec = yaml.getConfigurationSection("escrows");
                if (failPaidSave.get() && sec != null) {
                    for (String k : sec.getKeys(false)) {
                        var entry = sec.getConfigurationSection(k);
                        if (entry != null && "PAID".equals(entry.getString("status"))) {
                            return false;
                        }
                    }
                }
                yaml.save(target);
                return true;
            };
            DeathEscrowStore escrowStore = new DeathEscrowStore(fx.plugin(), hook, stubItemCodec());
            DeathKeepUpgradeStore upgradeStore = new DeathKeepUpgradeStore(fx.plugin(), DeathKeepUpgradeConfig.defaults());
            assertTrue(upgradeStore.setLevel(playerId, DeathKeepUpgradeType.FREE_SLOTS, 1));
            DeathKeepPricing pricing = new DeathKeepPricing(2, 10_000L, 0.8d);
            DeathKeepService service = new DeathKeepService(fx.plugin(), escrowStore, pricing, upgradeStore);

            DeathEscrow escrow = escrowStore.create(
                    player,
                    new Location(fx.world(), 4, 64, 4),
                    List.of(new StubStack(Material.DIAMOND_SWORD, 1), new StubStack(Material.DIRT, 2)));
            assertNotNull(escrow);
            assertTrue(escrow.toggleSelected(0));

            // First attempt fails to persist OPEN -> PAID: must revert status=OPEN AND settled=false.
            assertFalse(service.beginPay(player, escrow));
            assertEquals(DeathEscrow.Status.OPEN, escrow.status());
            assertFalse(escrow.isSettled(), "pre-persist zero-coin failure must release settled lock");
            assertTrue(givenItems.isEmpty());
            assertTrue(droppedItems.isEmpty());

            // Persistence recovers -> same-process retry succeeds cleanly.
            failPaidSave.set(false);
            assertTrue(service.beginPay(player, escrow));
            assertEquals(1, givenItems.size());
            assertEquals(Material.DIAMOND_SWORD, givenItems.get(0).getType());
            service.onWorldSaved("world");
            assertEquals(1, droppedItems.size());
            assertEquals(Material.DIRT, droppedItems.get(0).getType());
            assertTrue(escrowStore.openFor(playerId).isEmpty());
        } finally {
            fx.restore();
        }
    }

    @Test
    void r2N1BagContainingZeroOracleItemIsInvalidEvenWithFreeSlotsAndValidBagAddsContentEnchantBonus(
            @TempDir Path tempDir) throws Exception {
        AtomicBoolean bagContainsZeroOracleItem = new AtomicBoolean(true);
        AtomicInteger holdCalls = new AtomicInteger();
        List<ItemStack> droppedItems = new ArrayList<>();
        List<ItemStack> givenItems = new ArrayList<>();
        CurrencyService currency = new CurrencyService() {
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
                holdCalls.incrementAndGet();
                return CompletableFuture.completedFuture(PostingResult.held(new OperationId("h-" + holdCalls.get()), false));
            }

            @Override
            public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
                return CompletableFuture.completedFuture(PostingResult.committed(request.holdOperationId(), false));
            }
        };
        PriceOracleService oracle = proxy(PriceOracleService.class, (p, m, a) -> {
            if ("getQuote".equals(m.getName()) && a.length == 1 && a[0] instanceof String targetId) {
                if ("minecraft:bundle".equals(targetId)) {
                    return Optional.of(new PriceOracleService.Quote(targetId, 10.0d, 1L, 0L, "test"));
                }
                if ("minecraft:diamond".equals(targetId)) {
                    return Optional.of(new PriceOracleService.Quote(targetId, 0.0d, 1L, 0L, "test"));
                }
                if ("minecraft:diamond_sword".equals(targetId)) {
                    return Optional.of(new PriceOracleService.Quote(targetId, 20.0d, 1L, 0L, "test"));
                }
            }
            return Optional.empty();
        });

        ItemStack enchantedInnerSword = enchantedItem(Material.DIAMOND_SWORD, 1, Map.of(Enchantment.SHARPNESS, 4));
        DeathKeepPricing.BagPort testBagPort = new DeathKeepPricing.BagPort() {
            @Override
            public boolean isBag(ItemStack stack) {
                return stack != null && stack.getType() == Material.BUNDLE;
            }

            @Override
            public long contentsValueMinor(
                    ItemStack bag, java.util.function.ToLongFunction<ItemStack> quoteUnit) {
                List<ItemStack> contents = bagContainsZeroOracleItem.get()
                        ? List.of(new StubStack(Material.DIAMOND, 1))
                        : List.of(enchantedInnerSword);
                long total = 0L;
                for (ItemStack inner : contents) {
                    total = Math.addExact(
                            total, Math.multiplyExact(quoteUnit.applyAsLong(inner), inner.getAmount()));
                }
                return total;
            }
        };

        Fixture fx = createFixture(tempDir, currency, oracle, droppedItems);
        try {
            UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000e04");
            Player player = fakePlayer(playerId, fx.world(), givenItems);
            DeathEscrowStore escrowStore = new DeathEscrowStore(fx.plugin(), (yaml, target) -> {
                yaml.save(target);
                return true;
            }, stubItemCodec());
            DeathKeepUpgradeStore upgradeStore = new DeathKeepUpgradeStore(fx.plugin(), DeathKeepUpgradeConfig.defaults());
            DeathKeepPricing pricing = new DeathKeepPricing(
                    2, 10_000L, 0.8d, 45, 2000, Map.of(), DeathKeepUpgradeConfig.defaults(), testBagPort);
            DeathKeepService service = new DeathKeepService(fx.plugin(), escrowStore, pricing, upgradeStore);

            DeathEscrow escrow = escrowStore.create(
                    player, new Location(fx.world(), 5, 64, 5), List.of(new StubStack(Material.BUNDLE, 1)));
            assertNotNull(escrow);
            assertTrue(escrow.toggleSelected(0));

            // Case (a): Bag containing Oracle price=0.0 plain item with FREE_SLOTS Lv5 -> valid=false & beginPay=false
            assertTrue(upgradeStore.setLevel(playerId, DeathKeepUpgradeType.FREE_SLOTS, 5));
            DeathKeepPricing.ItemQuote invalidBagQuote = pricing.quoteItem(new StubStack(Material.BUNDLE, 1));
            assertFalse(invalidBagQuote.valid(), "Oracle 0-price item inside bag must invalidate ItemQuote");
            DeathKeepPricing.SelectionQuote invalidSelWithFree = pricing.quoteSelection(
                    escrow.selectedItems(), upgradeStore.get(playerId));
            assertFalse(invalidSelWithFree.valuationValid());
            assertFalse(invalidSelWithFree.allCoveredByFreeSlots());
            assertFalse(service.beginPay(player, escrow));
            assertEquals(DeathEscrow.Status.OPEN, escrow.status());
            assertEquals(0, holdCalls.get());

            // Case (b): Same bag without free slots -> paid path also rejected
            assertTrue(upgradeStore.setLevel(playerId, DeathKeepUpgradeType.FREE_SLOTS, 0));
            DeathKeepPricing.SelectionQuote invalidSelPaid = pricing.quoteSelection(
                    escrow.selectedItems(), upgradeStore.get(playerId));
            assertFalse(invalidSelPaid.valuationValid());
            assertFalse(service.beginPay(player, escrow));
            assertEquals(DeathEscrow.Status.OPEN, escrow.status());
            assertEquals(0, holdCalls.get());

            // Case (c): Valid Oracle + enchanted item inside bag -> valid=true, content enchant bonus added, beginPay succeeds
            bagContainsZeroOracleItem.set(false);
            DeathKeepPricing.ItemQuote validBagQuote = pricing.quoteItem(new StubStack(Material.BUNDLE, 1));
            assertTrue(validBagQuote.valid());
            // Outer bag unit (10.00 -> 1000) + inner Diamond Sword (20.00 -> 2000) + Sharpness IV (round(45 * sqrt(4)) * 100 = 9000) = 12000 total minor
            assertEquals(1_000L, validBagQuote.unitMinor());
            assertEquals(12_000L, validBagQuote.totalMinor());
            assertTrue(service.beginPay(player, escrow));
            assertEquals(1, holdCalls.get());
            assertEquals(1, givenItems.size());
            assertEquals(Material.BUNDLE, givenItems.get(0).getType());
        } finally {
            fx.restore();
        }
    }

    private static ItemStack enchantedItem(Material material, int amount, Map<Enchantment, Integer> enchants) {
        PersistentDataContainer pdc = proxy(PersistentDataContainer.class, (p, m, a) -> switch (m.getName()) {
            case "getKeys" -> java.util.Set.<NamespacedKey>of();
            case "has" -> false;
            default -> null;
        });
        ItemMeta meta = proxy(ItemMeta.class, (p, m, a) -> switch (m.getName()) {
            case "getEnchants" -> enchants;
            case "getPersistentDataContainer" -> pdc;
            default -> null;
        });
        return new ItemStack() {
            @Override
            public Material getType() {
                return material;
            }

            @Override
            public int getAmount() {
                return amount;
            }

            @Override
            public boolean hasItemMeta() {
                return true;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }

            @Override
            public Map<Enchantment, Integer> getEnchantments() {
                return enchants;
            }
        };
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

    private record Fixture(FuguPlayerUxPlugin plugin, World world, Server previous) {
        void restore() {
            setBukkitServer(previous);
        }
    }

    private static Fixture createFixture(
            Path tempDir,
            CurrencyService currencyService,
            PriceOracleService oracleService,
            List<ItemStack> droppedItems) throws Exception {
        Logger logger = Logger.getLogger("DeathKeepUpgradeStoreTest");
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.OFF);

        List<Item> liveWorldItems = new ArrayList<>();
        World world = proxy(World.class, (p, m, a) -> switch (m.getName()) {
            case "getName" -> "world";
            case "getEntitiesByClass" -> liveWorldItems;
            case "dropItemNaturally" -> {
                if (a.length >= 2 && a[1] instanceof ItemStack stack) {
                    droppedItems.add(stack);
                    Map<NamespacedKey, Object> entityPdc = new LinkedHashMap<>();
                    PersistentDataContainer pdc = proxy(PersistentDataContainer.class, (pp, pm, pa) -> switch (pm.getName()) {
                        case "get" -> entityPdc.get(pa[0]);
                        case "set" -> {
                            entityPdc.put((NamespacedKey) pa[0], pa[2]);
                            yield null;
                        }
                        case "remove" -> {
                            entityPdc.remove(pa[0]);
                            yield null;
                        }
                        case "has" -> entityPdc.containsKey(pa[0]);
                        default -> null;
                    });
                    Item item = proxy(Item.class, (ip, im, ia) -> switch (im.getName()) {
                        case "getPersistentDataContainer" -> pdc;
                        case "isDead" -> false;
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
        PluginManager pm = proxy(PluginManager.class, (p, m, a) -> null);
        @SuppressWarnings("deprecation")
        UnsafeValues unsafe = proxy(UnsafeValues.class, (p, m, a) -> null);
        ControlContext ctx = new ControlContext(new DeploymentId("dep-test"), 1L);
        ControlPlaneService controlPlane = new ControlPlaneService() {
            @Override
            public AdoptResult adoptContract(AdoptRequest request) {
                return AdoptResult.ok(ctx, CoreLocalState.ACTIVE);
            }

            @Override
            public StatusResult status() {
                return new StatusResult(FuguErrorCode.OK, CoreLocalState.ACTIVE, Optional.of(ctx));
            }
        };
        FuguPlayerUxPlugin plugin = allocate(FuguPlayerUxPlugin.class);
        ServicesManager services = proxy(ServicesManager.class, (p, m, a) -> {
            if ("load".equals(m.getName()) && a.length == 1 && a[0] == PriceOracleService.class) {
                return oracleService;
            }
            if ("getRegistration".equals(m.getName()) && a.length == 1) {
                if (a[0] == CurrencyService.class) {
                    return new RegisteredServiceProvider<>(CurrencyService.class, currencyService, ServicePriority.Normal, plugin);
                }
                if (a[0] == ControlPlaneService.class) {
                    return new RegisteredServiceProvider<>(ControlPlaneService.class, controlPlane, ServicePriority.Normal, plugin);
                }
            }
            return null;
        });
        Server server = proxy(Server.class, (p, m, a) -> switch (m.getName()) {
            case "isPrimaryThread" -> true;
            case "getPluginManager" -> pm;
            case "getServicesManager" -> services;
            case "getUnsafe" -> unsafe;
            case "getWorld" -> (a.length == 1 && "world".equals(a[0])) ? world : null;
            case "getLogger" -> logger;
            default -> null;
        });
        Server prev = setBukkitServer(server);
        YamlConfiguration cfg = new YamlConfiguration();
        setField(JavaPlugin.class, plugin, "isEnabled", true);
        setField(JavaPlugin.class, plugin, "server", server);
        setField(JavaPlugin.class, plugin, "dataFolder", tempDir.toFile());
        setField(JavaPlugin.class, plugin, "newConfig", cfg);
        setField(JavaPlugin.class, plugin, "logger", logger);
        setField(FuguPlayerUxPlugin.class, plugin, "economy", new EconomyClient(plugin));
        return new Fixture(plugin, world, prev);
    }

    private static Player fakePlayer(UUID playerId, World world, List<ItemStack> addedItems) {
        ItemStack[] slots = new ItemStack[36];
        Map<NamespacedKey, Object> pdcStore = new LinkedHashMap<>();
        PlayerInventory inv = proxy(PlayerInventory.class, (p, m, a) -> switch (m.getName()) {
            case "getItem" -> slots[(Integer) a[0]];
            case "setItem" -> {
                slots[(Integer) a[0]] = (ItemStack) a[1];
                yield null;
            }
            case "addItem" -> {
                LinkedHashMap<Integer, ItemStack> leftover = new LinkedHashMap<>();
                if (a.length == 1 && a[0] instanceof ItemStack[] stacks) {
                    for (int i = 0; i < stacks.length; i++) {
                        int empty = -1;
                        for (int j = 0; j < slots.length; j++) {
                            if (slots[j] == null || slots[j].isEmpty()) {
                                empty = j;
                                break;
                            }
                        }
                        if (empty >= 0) {
                            slots[empty] = stacks[i].clone();
                            addedItems.add(stacks[i]);
                        } else {
                            leftover.put(i, stacks[i]);
                        }
                    }
                }
                yield leftover;
            }
            default -> null;
        });
        PersistentDataContainer pdc = proxy(PersistentDataContainer.class, (p, m, a) -> switch (m.getName()) {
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
        return proxy(Player.class, (p, m, a) -> switch (m.getName()) {
            case "getUniqueId" -> playerId;
            case "isOnline" -> true;
            case "getWorld" -> world;
            case "getLocation" -> loc;
            case "getInventory" -> inv;
            case "getPersistentDataContainer" -> pdc;
            default -> null;
        });
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(
                DeathKeepUpgradeStoreTest.class.getClassLoader(),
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
                    Object res = handler.invoke(proxy, method, args == null ? new Object[0] : args);
                    return res != null ? res : defaultValue(method.getReturnType());
                });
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

    private static void setField(Class<?> owner, Object target, String name, Object value) throws Exception {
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
