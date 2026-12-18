package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests for Wave 4A {@link RaidArtifactCatalog}, {@link RaidArtifactItems}, HUD valuation, and {@link RaidArtifactExchangeService}. */
final class RaidArtifactCatalogTest {
    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    /** Binds a MATCH-probe billing service so the R3 currency gate is open (gate=true path). */
    private static void bindGateOpenBilling(RaidRunService runService, RaidConfig config) {
        RaidEntryBillingService.BillingGateway gateway =
                new RaidEntryBillingService.BillingGateway() {
                    @Override
                    public boolean isEconomyActive() {
                        return true;
                    }

                    @Override
                    public java.util.concurrent.CompletableFuture<Long> getBalanceMinorAsync(
                            UUID playerId, String currencyId) {
                        return java.util.concurrent.CompletableFuture.completedFuture(0L);
                    }

                    @Override
                    public java.util.concurrent.CompletableFuture<
                                    RaidEntryBillingService.PostingOutcome>
                            postSinkChargeAsync(
                                    UUID playerId,
                                    String currencyId,
                                    long minorCost,
                                    String idempotencyKey,
                                    String reason) {
                        return java.util.concurrent.CompletableFuture.completedFuture(
                                RaidEntryBillingService.PostingOutcome.COMMITTED);
                    }

                    @Override
                    public java.util.concurrent.CompletableFuture<
                                    RaidEntryBillingService.PostingOutcome>
                            postSourceRefundAsync(
                                    UUID playerId,
                                    String currencyId,
                                    long minorAmount,
                                    String idempotencyKey,
                                    String reason) {
                        return java.util.concurrent.CompletableFuture.completedFuture(
                                RaidEntryBillingService.PostingOutcome.COMMITTED);
                    }

                    @Override
                    public long probeMinorPerCoin() {
                        return Math.max(1L, config.minorPerCoin());
                    }
                };
        runService.bindEntryBillingService(
                new RaidEntryBillingService(
                        config,
                        null,
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                        gateway,
                        System::currentTimeMillis));
    }

    @Test
    void catalogHasTwentyFiveUniqueSpecsAcrossFiveTiersAndPreservesPdcAcrossClearToVanilla() {
        List<RaidArtifactCatalog.ArtifactSpec> specs = RaidArtifactCatalog.allSpecs();
        assertEquals(25, specs.size());
        Set<String> ids = new HashSet<>();
        for (RaidArtifactCatalog.ArtifactSpec s : specs) {
            assertTrue(ids.add(s.id()), "duplicate artifact id: " + s.id());
        }
        for (int t = 1; t <= 5; t++) {
            assertEquals(5, RaidArtifactCatalog.specsForTier(t).size());
        }

        RaidArtifactCatalog.RolledArtifact rolled =
                RaidArtifactCatalog.rollArtifact(4, new SplittableRandom(77L));
        assertEquals(rolled.coins() * 100L, rolled.valueMinor());

        ItemStack stack = RaidArtifactItems.createArtifact(rolled, "run-42");
        assertTrue(RaidLootTag.isRaidLoot(stack));
        assertEquals("run-42", RaidLootTag.runId(stack));
        assertEquals(rolled.valueMinor(), RaidArtifactItems.readAnyArtifactValueMinor(stack));
        assertEquals(0L, RaidArtifactItems.appraiseExtractedUnitMinor(stack), "unextracted must not sell");

        RaidLootTag.clearToVanilla(stack);
        assertFalse(RaidLootTag.isRaidLoot(stack));
        assertNull(RaidLootTag.runId(stack));
        assertEquals(rolled.valueMinor(), RaidArtifactItems.readAnyArtifactValueMinor(stack));
        assertEquals(rolled.valueMinor(), RaidArtifactItems.appraiseExtractedUnitMinor(stack));
        assertNotNull(stack.getItemMeta().displayName());
        assertNotNull(stack.getItemMeta().lore());
    }

    @Test
    void empiricalRunExpectedArtifactValuesMatchTierTargets() {
        for (RaidTier tier : RaidTier.values()) {
            double totalCoinsAcrossSeeds = 0.0;
            int samples = 30;
            for (int i = 0; i < samples; i++) {
                long seed = 10_000L + i * 97L;
                RaidBuildPlan plan =
                        RaidModuleSynthesizer.synthesize(
                                3, 4, tier.floors(), 8, 25, 256, 63, 4, seed, null, 12, 1);
                double mult = 1.0 + RaidMutator.bonusMultiplier(RaidMutator.selectForRun(tier, seed));
                Map<RaidChestSpec, List<RaidArtifactCatalog.RolledArtifact>> chests =
                        RaidArtifactCatalog.planRunChestArtifacts(tier, plan.chests(), seed, mult);
                long runCoins = 0L;
                for (List<RaidArtifactCatalog.RolledArtifact> list : chests.values()) {
                    for (RaidArtifactCatalog.RolledArtifact a : list) {
                        runCoins += a.coins();
                    }
                }
                for (RaidArtifactCatalog.RolledArtifact bossArt :
                        RaidArtifactCatalog.rollBossArtifacts(tier, seed, mult)) {
                    runCoins += bossArt.coins();
                }
                totalCoinsAcrossSeeds += runCoins;
            }
            double mean = totalCoinsAcrossSeeds / samples;
            assertTrue(
                    mean >= tier.expectedTreasureMin() && mean <= tier.expectedTreasureMax(),
                    tier.name()
                            + " expected mean inside ["
                            + tier.expectedTreasureMin()
                            + ", "
                            + tier.expectedTreasureMax()
                            + "], got "
                            + Math.round(mean));
        }
    }

    @Test
    void hudEstimationUsesArtifactMinorValueAndExchangeServiceHandlesSellInFlightAndRollback(
            @TempDir Path tempDir) {
        Server prev =
                BukkitServerTestSupport.install(
                        RaidLootTagVanillaTest.PaperRuntime.serverWith(
                                (m, a) -> "isPrimaryThread".equals(m.getName()) ? Boolean.TRUE : null));
        World overworld =
                BukkitServerTestSupport.proxy(
                        World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
        ItemStack[] storage = new ItemStack[36];
        PlayerInventory inv =
                BukkitServerTestSupport.proxy(
                        PlayerInventory.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getStorageContents" -> storage.clone();
                                    case "setItem" -> {
                                        storage[(Integer) a[0]] = (ItemStack) a[1];
                                        yield null;
                                    }
                                    case "addItem" -> {
                                        ItemStack[] items = (ItemStack[]) a[0];
                                        Map<Integer, ItemStack> overflow = new HashMap<>();
                                        for (int k = 0; k < items.length; k++) {
                                            ItemStack item = items[k];
                                            boolean placed = false;
                                            for (int i = 0; i < storage.length; i++) {
                                                if (storage[i] == null) {
                                                    storage[i] = item;
                                                    placed = true;
                                                    break;
                                                }
                                            }
                                            if (!placed) overflow.put(k, item);
                                        }
                                        yield overflow;
                                    }
                                    default -> null;
                                });
        Player player =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> P1;
                                    case "getName" -> "seller";
                                    case "isOnline" -> true;
                                    case "getWorld" -> overworld;
                                    case "getInventory" -> inv;
                                    case "saveData" -> true;
                                    default -> null;
                                });

        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService =
                new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        Path recoveryPath = tempDir.resolve("pending.yml");
        try {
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
                                    recoveryPath,
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
            bindGateOpenBilling(runService, config);

            RaidArtifactCatalog.RolledArtifact extractedRoll =
                    RaidArtifactCatalog.rollArtifact(3, new SplittableRandom(1L));
            ItemStack extracted = RaidArtifactItems.createArtifact(extractedRoll, "run-1");
            RaidLootTag.clearToVanilla(extracted);

            RaidArtifactCatalog.RolledArtifact inRaidRoll =
                    RaidArtifactCatalog.rollArtifact(2, new SplittableRandom(2L));
            ItemStack inRaid = RaidArtifactItems.createArtifact(inRaidRoll, "run-2");

            storage[0] = extracted;
            storage[1] = inRaid;

            assertEquals(
                    inRaidRoll.coins(),
                    RaidHudBridge.estimateCarriedLootCoins(player),
                    "HUD carried loot counts raid_loot artifact_value_minor / 100");

            CompletableFuture<RaidArtifactExchangeService.RewardOutcome> pendingFuture = new CompletableFuture<>();
            RaidArtifactExchangeService exchange =
                    new RaidArtifactExchangeService(
                            plugin,
                            config,
                            worldService,
                            runService,
                            new RaidMailboxFallback(
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                    (p, k, b, c) ->
                                            RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                            (uuid, cid, minor, idem) -> pendingFuture);

            RaidArtifactExchangeService.AppraisalSummary summary =
                    exchange.summarizeCarriedExtracted(player);
            assertEquals(1, summary.itemCount());
            assertEquals(extractedRoll.coins(), summary.totalCoins());

            // Start bulk exchange -> slot 0 consumed immediately, slot 1 (unextracted) untouched
            exchange.exchangeAllExtracted(player);
            assertNull(storage[0]);
            assertNotNull(storage[1]);

            // Concurrent second call ignored by inFlight lock
            exchange.exchangeAllExtracted(player);

            // Explicit Core rejection -> item restored back into inventory
            pendingFuture.complete(RaidArtifactExchangeService.RewardOutcome.EXPLICIT_REJECTED);
            assertNotNull(storage[0], "explicitly rejected payout must restore consumed artifact");
            assertEquals(extractedRoll.valueMinor(), RaidArtifactItems.appraiseExtractedUnitMinor(storage[0]));

            // P0-3: OUTCOME_UNKNOWN must NEVER return items (anti-double-minting)
            CompletableFuture<RaidArtifactExchangeService.RewardOutcome> unknownFuture =
                    CompletableFuture.completedFuture(RaidArtifactExchangeService.RewardOutcome.OUTCOME_UNKNOWN);
            RaidArtifactExchangeService unknownExchange =
                    new RaidArtifactExchangeService(
                            plugin,
                            config,
                            worldService,
                            runService,
                            new RaidMailboxFallback(
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                    (p, k, b, c) ->
                                            RaidMailboxFallback.DeliveryOutcome.DELIVERED),
                            (uuid, cid, minor, idem) -> unknownFuture);
            unknownExchange.exchangeAllExtracted(player);
            assertNull(storage[0], "OUTCOME_UNKNOWN must NOT restore consumed artifact");

            // P0-3: Pre-scan overflow preserves ALL slots cleanly without deleting earlier slots
            ItemStack validArt = RaidArtifactItems.createArtifact(extractedRoll, "run-ov1");
            RaidLootTag.clearToVanilla(validArt);
            ItemStack hugeArt = new ItemStack(org.bukkit.Material.NETHER_STAR, 10_000_000);
            var hugeMeta = hugeArt.getItemMeta();
            hugeMeta.getPersistentDataContainer().set(RaidArtifactItems.ARTIFACT_ID_KEY, org.bukkit.persistence.PersistentDataType.STRING, "t4_astral_star");
            hugeMeta.getPersistentDataContainer().set(RaidArtifactItems.ARTIFACT_TIER_KEY, org.bukkit.persistence.PersistentDataType.INTEGER, 4);
            hugeMeta.getPersistentDataContainer().set(RaidArtifactItems.ARTIFACT_VALUE_MINOR_KEY, org.bukkit.persistence.PersistentDataType.LONG, RaidArtifactCatalog.MAX_UNIT_MINOR);
            hugeArt.setItemMeta(hugeMeta);
            storage[0] = validArt;
            storage[2] = hugeArt;
            CompletableFuture<RaidArtifactExchangeService.RewardOutcome> okFuture =
                    CompletableFuture.completedFuture(RaidArtifactExchangeService.RewardOutcome.OK);
            RaidArtifactExchangeService okExchange =
                    new RaidArtifactExchangeService(
                            plugin,
                            config,
                            worldService,
                            runService,
                            new RaidMailboxFallback(
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                    (p, k, b, c) ->
                                            RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                            (uuid, cid, minor, idem) -> okFuture);
            okExchange.exchangeAllExtracted(player);
            assertNotNull(storage[0], "overflow must abort before removing earlier slot 0");
            assertNotNull(storage[2], "overflow must keep slot 2 intact");
            storage[2] = null;

            // P0-3: Explicit reject when inventory is full + mailbox CORE_UNAVAILABLE persists into RecoveryStore
            ItemStack[] fullFiller = new ItemStack[storage.length];
            System.arraycopy(storage, 0, fullFiller, 0, storage.length);
            for (int f = 3; f < storage.length; f++) {
                storage[f] = new ItemStack(org.bukkit.Material.STONE, 1);
            }
            CompletableFuture<RaidArtifactExchangeService.RewardOutcome> rejectDelayFuture = new CompletableFuture<>();
            RaidArtifactExchangeService fullRejectExchange =
                    new RaidArtifactExchangeService(
                            plugin,
                            config,
                            worldService,
                            runService,
                            new RaidMailboxFallback(
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                    (p, k, b, c) ->
                                            RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                            (uuid, cid, minor, idem) -> rejectDelayFuture);
            fullRejectExchange.exchangeAllExtracted(player);
            assertNull(storage[0]);
            // Fill slot 0 before callback so addItem overflows 100%
            storage[0] = new ItemStack(org.bukkit.Material.STONE, 1);
            storage[2] = new ItemStack(org.bukkit.Material.STONE, 1);
            rejectDelayFuture.complete(RaidArtifactExchangeService.RewardOutcome.EXPLICIT_REJECTED);
            RaidRecoveryStore checkStore =
                    new RaidRecoveryStore(recoveryPath, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            var recovered = checkStore.load();
            assertTrue(recovered.containsKey(P1) && !recovered.get(P1).items().isEmpty(),
                    "failed mailbox on rejected exchange must persist items into RaidRecoveryStore");

            // Succeed on normal clean sale
            storage[0] = RaidArtifactItems.createArtifact(extractedRoll, "run-clean");
            RaidLootTag.clearToVanilla(storage[0]);
            okExchange.exchangeAllExtracted(player);
            assertNull(storage[0], "succeeded sale consumes extracted artifact");
            assertNotNull(storage[1], "unextracted artifact must never be sold");
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void r2p21AndR2p22StaleEpochRejectedAndLobbyGuiOverflowButtonText(@TempDir Path tempDir) {
        // R2-P2-1: STALE_CONTROL_EPOCH is pre-commit reject -> EXPLICIT_REJECTED so consumed artifacts return immediately
        assertEquals(
                RaidArtifactExchangeService.RewardOutcome.EXPLICIT_REJECTED,
                RaidArtifactExchangeService.classifyRewardOutcome(
                        dev.fugu.contracts.error.FuguErrorCode.STALE_CONTROL_EPOCH, null));
        assertEquals(
                RaidArtifactExchangeService.RewardOutcome.OUTCOME_UNKNOWN,
                RaidArtifactExchangeService.classifyRewardOutcome(
                        dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN, null));

        // R2-P2-2: RaidLobbyGui shows overflow warning label/lore when AppraisalSummary.overflow() is true
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        try {
            World overworld = BukkitServerTestSupport.proxy(World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
            ItemStack hugeArt = new ItemStack(org.bukkit.Material.NETHER_STAR, 10_000_000);
            var hugeMeta = hugeArt.getItemMeta();
            hugeMeta.getPersistentDataContainer().set(RaidArtifactItems.ARTIFACT_ID_KEY, org.bukkit.persistence.PersistentDataType.STRING, "t4_astral_star");
            hugeMeta.getPersistentDataContainer().set(RaidArtifactItems.ARTIFACT_TIER_KEY, org.bukkit.persistence.PersistentDataType.INTEGER, 4);
            hugeMeta.getPersistentDataContainer().set(RaidArtifactItems.ARTIFACT_VALUE_MINOR_KEY, org.bukkit.persistence.PersistentDataType.LONG, RaidArtifactCatalog.MAX_UNIT_MINOR);
            hugeArt.setItemMeta(hugeMeta);
            ItemStack[] storage = new ItemStack[] {hugeArt};
            PlayerInventory inv = BukkitServerTestSupport.proxy(PlayerInventory.class, (m, a) -> switch (m.getName()) {
                case "getStorageContents" -> storage;
                default -> null;
            });
            Player viewer = BukkitServerTestSupport.proxy(Player.class, (m, a) -> switch (m.getName()) {
                case "getUniqueId" -> P1;
                case "getName" -> "overflowViewer";
                case "getWorld" -> overworld;
                case "getInventory" -> inv;
                default -> null;
            });
            Server s = BukkitServerTestSupport.server((m, a) -> switch (m.getName()) {
                case "getPlayer" -> P1.equals(a[0]) ? viewer : null;
                default -> {
                    try { yield m.invoke(RaidLootTagVanillaTest.PaperRuntime.defaultServer(), a); } catch (Exception ex) { yield null; }
                }
            });
            BukkitServerTestSupport.install(s);
            JavaPlugin plugin = TestPluginSupport.plugin(new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            RaidConfig config = new RaidConfig(plugin);
            RaidWorldService ws = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
            RaidRunService rs = new RaidRunService(plugin, config, ws,
                    new RaidMailboxFallback(RaidLootTagVanillaTest.PaperRuntime.silentLogger(), (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                    new RaidRecoveryStore(tempDir.resolve("pending.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
            RaidArtifactExchangeService exSvc = new RaidArtifactExchangeService(
                    plugin, config, ws, rs,
                    new RaidMailboxFallback(RaidLootTagVanillaTest.PaperRuntime.silentLogger(), (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                    (u, c, m, i) -> CompletableFuture.completedFuture(RaidArtifactExchangeService.RewardOutcome.OK));
            RaidLobbyService lobbySvc = new RaidLobbyService();
            RaidLobbyGui gui = new RaidLobbyGui(lobbySvc, rs);
            gui.bindWave4Services(null, exSvc);
            ItemStack[] guiSlots = new ItemStack[RaidLobbyGui.GUI_SIZE];
            org.bukkit.inventory.Inventory guiInv = BukkitServerTestSupport.proxy(org.bukkit.inventory.Inventory.class, (m, a) -> switch (m.getName()) {
                case "getSize" -> guiSlots.length;
                case "setItem" -> { guiSlots[(Integer) a[0]] = (ItemStack) a[1]; yield null; }
                case "getItem" -> guiSlots[(Integer) a[0]];
                default -> null;
            });
            gui.populateInventory(P1, guiInv);
            ItemStack btn = guiInv.getItem(RaidLobbyGui.SLOT_SELL_ARTIFACTS);
            assertNotNull(btn);
            String display = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(btn.getItemMeta().displayName());
            assertTrue(display.contains("上限超過"), "overflow summary must show overflow warning instead of missing-items text: " + display);
            ws.shutdown();
        } finally {
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void offThreadCompletionWhilePluginDisabledClearsInFlightWithoutCallingBukkitOrCallback(
            @TempDir Path tempDir) {
        java.util.concurrent.atomic.AtomicBoolean primaryThread =
                new java.util.concurrent.atomic.AtomicBoolean(true);
        java.util.concurrent.atomic.AtomicBoolean callbackInvoked =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicBoolean playerOnlineChecked =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        Server prev =
                BukkitServerTestSupport.install(
                        RaidLootTagVanillaTest.PaperRuntime.serverWith(
                                (m, a) -> "isPrimaryThread".equals(m.getName()) ? primaryThread.get() : null));
        World overworld =
                BukkitServerTestSupport.proxy(
                        World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
        RaidArtifactCatalog.RolledArtifact roll =
                RaidArtifactCatalog.rollArtifact(2, new SplittableRandom(7L));
        ItemStack art = RaidArtifactItems.createArtifact(roll, "run-offthread");
        RaidLootTag.clearToVanilla(art);
        ItemStack[] storage = new ItemStack[] {art};
        PlayerInventory inv =
                BukkitServerTestSupport.proxy(
                        PlayerInventory.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getStorageContents" -> storage.clone();
                                    case "setItem" -> {
                                        storage[(Integer) a[0]] = (ItemStack) a[1];
                                        yield null;
                                    }
                                    default -> null;
                                });
        Player player =
                BukkitServerTestSupport.proxy(
                        Player.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getUniqueId" -> P1;
                                    case "getName" -> "seller";
                                    case "isOnline" -> {
                                        if (!primaryThread.get()) {
                                            playerOnlineChecked.set(true);
                                        }
                                        yield true;
                                    }
                                    case "getWorld" -> overworld;
                                    case "getInventory" -> inv;
                                    case "saveData" -> true;
                                    default -> null;
                                });
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService ws =
                new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        try {
            RaidRunService rs =
                    new RaidRunService(
                            plugin,
                            config,
                            ws,
                            new RaidMailboxFallback(
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                    (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                            new RaidRecoveryStore(
                                    tempDir.resolve("pending-offthread.yml"),
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
            bindGateOpenBilling(rs, config);
            CompletableFuture<RaidArtifactExchangeService.RewardOutcome> future = new CompletableFuture<>();
            RaidArtifactExchangeService exchange =
                    new RaidArtifactExchangeService(
                            plugin,
                            config,
                            ws,
                            rs,
                            new RaidMailboxFallback(
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                    (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                            (u, c, m, i) -> future);
            exchange.exchangeAllExtracted(player, () -> callbackInvoked.set(true));
            assertTrue(exchange.isInFlight(P1));

            primaryThread.set(false);
            future.complete(RaidArtifactExchangeService.RewardOutcome.EXPLICIT_REJECTED);

            assertFalse(exchange.isInFlight(P1));
            assertFalse(callbackInvoked.get());
            assertFalse(playerOnlineChecked.get());
            // B-230 G7-M40-02: not inventory-added off-thread, but the explicit rejection must be
            // discharged to the file-backed recovery store instead of being silently lost.
            assertNull(storage[0]);
            RaidRecoveryStore checkStore =
                    new RaidRecoveryStore(
                            tempDir.resolve("pending-offthread.yml"),
                            RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            var recoveredOffthread = checkStore.load();
            assertTrue(
                    recoveredOffthread.containsKey(P1)
                            && !recoveredOffthread.get(P1).items().isEmpty(),
                    "disabled/off-thread EXPLICIT_REJECTED must persist items into RaidRecoveryStore");
            assertTrue(
                    exchange.pendingJournalEntries().stream()
                            .noneMatch(e -> e.phase() == RaidExchangeJournal.Phase.RETURN_PENDING),
                    "file-only return must not leave the exchange stuck in RETURN_PENDING");
        } finally {
            ws.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }
}
