package dev.fugu.minion;

import com.artillexstudios.axminions.api.minions.Minion;
import com.artillexstudios.axminions.api.minions.miniontype.MinionType;
import com.artillexstudios.axminions.api.minions.miniontype.MinionTypes;
import com.artillexstudios.axminions.api.utils.Keys;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.entitlement.EntitlementDeliveryLookupRequest;
import dev.fugu.api.entitlement.EntitlementDeliveryLookupResult;
import dev.fugu.api.entitlement.RewardKeyLookupRequest;
import dev.fugu.api.entitlement.RewardKeyLookupResult;
import dev.fugu.api.life.LifeActivityAcceptanceQuery;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.skill.LifeSkillService;
import dev.fugu.contracts.control.ControlContext;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** Bukkit/Core-backed port implementations for the B-302 overhaul services. */
final class OverhaulPorts {

    private final FuguMinionBridgePlugin plugin;
    private final CoreServiceAccess core;
    private final AxMinionPlatform platform;
    private final ChainedLedger evidenceLedger;
    private final RestoreCoordinator.Gate restoreGate;
    private final ConcurrentHashMap<String, MilestoneService.GeneratedItem> generatedItemCache =
            new ConcurrentHashMap<>();

    OverhaulPorts(
            FuguMinionBridgePlugin plugin,
            CoreServiceAccess core,
            AxMinionPlatform platform,
            ChainedLedger evidenceLedger,
            RestoreCoordinator.Gate restoreGate) {
        this.plugin = plugin;
        this.core = core;
        this.platform = platform;
        this.evidenceLedger = evidenceLedger;
        this.restoreGate = restoreGate;
    }

    private Logger logger() {
        return plugin.getLogger();
    }

    private boolean playerOnline(UUID playerId) {
        try {
            Player player = playerId == null ? null : Bukkit.getPlayer(playerId);
            return player != null && player.isOnline();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private boolean hasSellPermission(UUID playerId) {
        try {
            Player player = playerId == null ? null : Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() && player.hasPermission("fugu.minion.sell");
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private boolean companionVerified(UUID playerId) {
        try {
            var sessions = core.companions();
            return sessions != null && playerId != null && sessions.verifyCurrent(playerId);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    UpgradeService.Ports upgradePorts() {
        return new UpgradeService.Ports() {
            @Override
            public boolean featureEnabled() {
                return plugin.overhaulFlags().upgradesEnabled();
            }

            @Override
            public boolean jarOk() {
                return platform != null && platform.jarOk();
            }

            @Override
            public boolean moneyScheduleOk() {
                return platform != null && platform.moneyScheduleOk();
            }

            @Override
            public boolean economyOk() {
                return platform != null
                        && plugin.failClosedEconomy() != null
                        && platform.economyMatches(plugin.failClosedEconomy());
            }

            @Override
            public boolean pluginEnabled() {
                return plugin.isEnabled();
            }

            @Override
            public boolean axEnabled() {
                return platform != null && platform.axEnabledNow();
            }

            @Override
            public ControlContext controlContext() {
                return core.controlContext();
            }

            @Override
            public boolean playerOnline(UUID playerId) {
                return OverhaulPorts.this.playerOnline(playerId);
            }

            @Override
            public boolean hasSellPermission(UUID playerId) {
                return OverhaulPorts.this.hasSellPermission(playerId);
            }

            @Override
            public boolean verifySession(UUID playerId, long generation) {
                try {
                    var sessions = core.companions();
                    return sessions != null
                            && playerId != null
                            && generation > 0L
                            && sessions.verifyCurrent(playerId, generation);
                } catch (RuntimeException | LinkageError ex) {
                    return false;
                }
            }

            @Override
            public long currentGeneration(String locKey) {
                PlacementGenerations generations = platform == null ? null : platform.generations();
                if (generations == null || !generations.ok()) {
                    return -1L;
                }
                return generations.current(locKey);
            }

            @Override
            public boolean submitApply(Runnable body) {
                return platform != null && platform.submitApply(body);
            }

            @Override
            public boolean submitApply(Runnable body, Runnable onDropped) {
                return platform != null && platform.submitApply(body, onDropped);
            }

            @Override
            public long currentSessionGeneration(UUID playerId) {
                try {
                    var sessions = core.companions();
                    if (sessions == null || playerId == null) {
                        return -1L;
                    }
                    return sessions.current(playerId).map(s -> s.generation()).orElse(-1L);
                } catch (RuntimeException | LinkageError ex) {
                    return -1L;
                }
            }

            @Override
            public java.util.concurrent.Executor executor() {
                return plugin.overhaulExecutorOrDirect();
            }

            @Override
            public boolean gateOpen() {
                return platform != null && platform.gateOpen();
            }

            @Override
            public long nextApplyTaskSeq() {
                return platform == null ? 0L : platform.nextApplyTaskSeq();
            }

            @Override
            public CompletableFuture<CurrencyService.PostingResult> postSinkCharge(
                    CurrencyService.PostingRequest request) {
                try {
                    CurrencyService currency = core.currency();
                    if (currency == null) {
                        return CompletableFuture.failedFuture(new IllegalStateException("CurrencyService unavailable"));
                    }
                    CompletableFuture<CurrencyService.PostingResult> future = currency.postSinkChargeAsync(request);
                    return future != null
                            ? future
                            : CompletableFuture.failedFuture(new IllegalStateException("null charge future"));
                } catch (RuntimeException | LinkageError ex) {
                    return CompletableFuture.failedFuture(ex);
                }
            }

            @Override
            public CompletableFuture<CurrencyService.ChargeLookupResult> lookupSinkCharge(
                    CurrencyService.ChargeLookupRequest request) {
                try {
                    CurrencyService currency = core.currency();
                    if (currency == null) {
                        return CompletableFuture.completedFuture(CurrencyService.ChargeLookupResult.unsupported());
                    }
                    CompletableFuture<CurrencyService.ChargeLookupResult> future =
                            currency.lookupSinkChargeAsync(request);
                    return future != null
                            ? future
                            : CompletableFuture.completedFuture(CurrencyService.ChargeLookupResult.error());
                } catch (RuntimeException | LinkageError ex) {
                    return CompletableFuture.completedFuture(CurrencyService.ChargeLookupResult.error());
                }
            }

            @Override
            public Optional<AxMinionPlatform.DbRow> selectByLocationId(int locationId) throws Exception {
                return platform.dbPort().selectByLocationId(locationId);
            }

            @Override
            public int casLevel(int id, int locationId, int fromLevel, int toLevel) throws Exception {
                return platform.dbPort().casLevel(id, locationId, fromLevel, toLevel);
            }

            @Override
            public boolean reflectLiveLevel(int locationId, int level) {
                Minion minion = platform.findLiveMinionByLocationId(locationId);
                return minion != null && platform.reflectLevel(minion, level);
            }

            @Override
            public void touchLiveMinion(int locationId) {
                try {
                    Minion minion = platform.findLiveMinionByLocationId(locationId);
                    if (minion != null) {
                        minion.updateArmour();
                        minion.updateInventories();
                    }
                } catch (RuntimeException | LinkageError ex) {
                    logger().log(Level.FINE, "minion display refresh failed", ex);
                }
            }

            @Override
            public void runOnMain(Runnable task) {
                OverhaulPorts.this.runOnMain(task);
            }

            @Override
            public void notifyPlayer(UUID playerId, String message) {
                try {
                    Player player = Bukkit.getPlayer(playerId);
                    if (player != null && player.isOnline()) {
                        player.sendMessage(message);
                    }
                } catch (RuntimeException | LinkageError ignored) {
                    // Best-effort notification only.
                }
            }

            @Override
            public ChainedLedger evidenceLedger() {
                return evidenceLedger;
            }

            @Override
            public RestoreCoordinator.Gate restoreGate() {
                return restoreGate;
            }

            @Override
            public Logger logger() {
                return OverhaulPorts.this.logger();
            }
        };
    }

    MilestoneService.Ports milestonePorts(Executor executor) {
        return new MilestoneService.Ports() {
            @Override
            public Logger logger() {
                return OverhaulPorts.this.logger();
            }

            @Override
            public Executor executor() {
                return executor;
            }

            @Override
            public boolean featureEnabled() {
                return plugin.overhaulFlags().milestoneRewardsEnabled();
            }

            @Override
            public boolean playerOnline(UUID owner) {
                return OverhaulPorts.this.playerOnline(owner);
            }

            @Override
            public boolean hasSellPermission(UUID owner) {
                return OverhaulPorts.this.hasSellPermission(owner);
            }

            @Override
            public boolean companionVerified(UUID owner) {
                return OverhaulPorts.this.companionVerified(owner);
            }

            @Override
            public Optional<LifeSkillService.LifeProfileSnapshot> profile(UUID owner) {
                try {
                    LifeSkillService life = core.life();
                    if (life == null || owner == null) {
                        return Optional.empty();
                    }
                    return Optional.ofNullable(life.getProfile(owner));
                } catch (RuntimeException | LinkageError ex) {
                    return Optional.empty();
                }
            }

            @Override
            public ControlContext controlContext() {
                return core.controlContext();
            }

            @Override
            public String currencyId() {
                return plugin.currencyIdValue();
            }

            @Override
            public RewardKeyLookupResult lookupRewardByKey(RewardKeyLookupRequest request) {
                var entitlements = core.entitlements();
                if (entitlements == null) {
                    return RewardKeyLookupResult.lookupUnavailable(
                            dev.fugu.contracts.error.FuguErrorCode.INTERNAL, "EntitlementService unavailable");
                }
                return entitlements.lookupRewardByKey(request);
            }

            @Override
            public OperationService.OperationResult executeRewardGuarded(
                    OperationService.GuardedRewardRequest request) {
                var operations = core.operations();
                if (operations == null) {
                    return OperationService.OperationResult.error(
                            dev.fugu.contracts.error.FuguErrorCode.INTERNAL);
                }
                try {
                    return operations.executeRewardGuarded(request);
                } catch (RuntimeException | LinkageError ex) {
                    return OperationService.OperationResult.error(
                            dev.fugu.contracts.error.FuguErrorCode.INTERNAL);
                }
            }

            @Override
            public Optional<MilestoneService.Baseline> restoreLedgerBaseline() {
                return OverhaulPorts.this.restoreLedgerBaselineDirect();
            }

            @Override
            public EntitlementDeliveryLookupResult lookupDelivery(EntitlementDeliveryLookupRequest request) {
                var entitlements = core.entitlements();
                if (entitlements == null) {
                    return EntitlementDeliveryLookupResult.lookupUnavailable("EntitlementService unavailable");
                }
                return entitlements.lookupDelivery(request);
            }

            @Override
            public Optional<MilestoneService.GeneratedItem> generateItem(String typeId) {
                return OverhaulPorts.this.generateItemCached(typeId);
            }

            @Override
            public RestoreCoordinator.Gate restoreGate() {
                return restoreGate;
            }
        };
    }

    MilestoneClaimGuard.Ports guardPorts() {
        return new MilestoneClaimGuard.Ports() {
            @Override
            public boolean featureEnabled() {
                return plugin.overhaulFlags().milestoneRewardsEnabled();
            }

            @Override
            public boolean playerOnline(UUID owner) {
                return OverhaulPorts.this.playerOnline(owner);
            }

            @Override
            public boolean hasSellPermission(UUID owner) {
                return OverhaulPorts.this.hasSellPermission(owner);
            }

            @Override
            public boolean companionVerified(UUID owner) {
                try {
                    var sessions = core.companions();
                    return sessions != null
                            && owner != null
                            && sessions.verifyCurrent(owner, EntitlementClaimGuardType());
                } catch (RuntimeException | LinkageError ex) {
                    return false;
                }
            }

            private String EntitlementClaimGuardType() {
                return "minion_reward";
            }

            @Override
            public Optional<MilestoneService.PdcInfo> inspectItem(String itemB64) {
                return inspectItemB64(itemB64);
            }
        };
    }

    LifeXpService.Ports lifeXpPorts() {
        return new LifeXpService.Ports() {
            @Override
            public Logger logger() {
                return OverhaulPorts.this.logger();
            }

            @Override
            public boolean featureEnabled() {
                return plugin.overhaulFlags().lifeXpEnabled();
            }

            @Override
            public LifeSkillService lifeService() {
                return core.life();
            }

            @Override
            public LifeActivityAcceptanceQuery acceptanceQuery() {
                return core.acceptanceQuery();
            }

            @Override
            public RestoreCoordinator.Gate restoreGate() {
                return restoreGate;
            }

            @Override
            public long callTimeoutMillis() {
                return 30_000L;
            }
        };
    }

    /** L0 baseline read API (direct call; unavailable/!ok means guarded issuance held). */
    Optional<MilestoneService.Baseline> restoreLedgerBaselineDirect() {
        try {
            var entitlements = core.entitlements();
            ControlContext context = core.controlContext();
            if (entitlements == null || context == null) {
                return Optional.empty();
            }
            var result =
                    entitlements.restoreLedgerBaseline(
                            new dev.fugu.api.entitlement.RestoreLedgerBaselineRequest(context));
            if (result == null) {
                return Optional.empty();
            }
            return Optional.of(
                    new MilestoneService.Baseline(
                            result.ok(),
                            result.restoreLedgerGeneration(),
                            result.minCoreOperationsCount(),
                            result.restoreCheckpointId()));
        } catch (Throwable ex) {
            return Optional.empty();
        }
    }

    void runOnMain(Runnable task) {
        try {
            if (Bukkit.isPrimaryThread()) {
                task.run();
                return;
            }
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (Throwable ex) {
            logger().log(Level.FINE, "main-thread hop dropped", ex);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Milestone item generation/inspection (real AxMinions items + PDC)
    // ---------------------------------------------------------------------------------------------

    void pregenerateMilestoneItems() {
        for (String typeId : MilestoneSupport.ALLOWED_IDS) {
            generateItemOnMain(typeId).ifPresent(item -> generatedItemCache.put(typeId, item));
        }
    }

    Optional<MilestoneService.GeneratedItem> generateItemCached(String typeId) {
        MilestoneService.GeneratedItem cached = generatedItemCache.get(typeId);
        if (cached != null) {
            return Optional.of(cached);
        }
        if (Bukkit.isPrimaryThread()) {
            Optional<MilestoneService.GeneratedItem> generated = generateItemOnMain(typeId);
            generated.ifPresent(item -> generatedItemCache.put(typeId, item));
            return generated;
        }
        try {
            CompletableFuture<Optional<MilestoneService.GeneratedItem>> future = new CompletableFuture<>();
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                Optional<MilestoneService.GeneratedItem> generated = generateItemOnMain(typeId);
                                generated.ifPresent(item -> generatedItemCache.put(typeId, item));
                                future.complete(generated);
                            });
            return future.get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Throwable ex) {
            return Optional.empty();
        }
    }

    private Optional<MilestoneService.GeneratedItem> generateItemOnMain(String typeId) {
        try {
            MinionType type = MinionTypes.valueOf(typeId);
            if (type == null) {
                return Optional.empty();
            }
            ItemStack item = type.getItem(1, 0L, 0L);
            if (item == null || item.getType() == Material.AIR) {
                return Optional.empty();
            }
            byte[] bytes = item.serializeAsBytes();
            Optional<MilestoneService.PdcInfo> pdc = inspectItemBytes(bytes);
            if (pdc.isEmpty()) {
                return Optional.empty();
            }
            MilestoneService.PdcInfo info = pdc.get();
            return Optional.of(
                    new MilestoneService.GeneratedItem(
                            bytes, info.type(), info.level(), info.statistics(), info.charge()));
        } catch (Throwable ex) {
            logger().log(Level.WARNING, "milestone item generation failed type=" + typeId, ex);
            return Optional.empty();
        }
    }

    static Optional<MilestoneService.PdcInfo> inspectItemB64(String itemB64) {
        try {
            byte[] bytes = Base64.getDecoder().decode(itemB64);
            return inspectItemBytes(bytes);
        } catch (Throwable ex) {
            return Optional.empty();
        }
    }

    static Optional<MilestoneService.PdcInfo> inspectItemBytes(byte[] bytes) {
        try {
            ItemStack stack = ItemStack.deserializeBytes(bytes);
            if (stack == null || stack.getType() == Material.AIR) {
                return Optional.empty();
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return Optional.empty();
            }
            PersistentDataContainer container = meta.getPersistentDataContainer();
            String type = container.get(Keys.MINION_TYPE, PersistentDataType.STRING);
            Integer level = container.get(Keys.LEVEL, PersistentDataType.INTEGER);
            if (level == null) {
                Long asLong = container.get(Keys.LEVEL, PersistentDataType.LONG);
                level = asLong == null ? null : asLong.intValue();
            }
            Long statistics = container.get(Keys.STATISTICS, PersistentDataType.LONG);
            if (statistics == null) {
                Integer asInt = container.get(Keys.STATISTICS, PersistentDataType.INTEGER);
                statistics = asInt == null ? null : asInt.longValue();
            }
            Long charge = container.get(Keys.CHARGE, PersistentDataType.LONG);
            if (charge == null) {
                Integer asInt = container.get(Keys.CHARGE, PersistentDataType.INTEGER);
                charge = asInt == null ? null : asInt.longValue();
            }
            return Optional.of(new MilestoneService.PdcInfo(type, level, statistics, charge));
        } catch (Throwable ex) {
            return Optional.empty();
        }
    }
}
