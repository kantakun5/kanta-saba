package dev.fugu.raid;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * One-click Lobby exchange service for extracted Raid Appraised Artifacts: pre-validates total
 * minor sums before touching any inventory slot, classifies Core reward posting strictly as {@code
 * OK} / {@code EXPLICIT_REJECTED} / {@code OUTCOME_UNKNOWN} to eliminate both silent loss and
 * double-minting, and persists any failed mailbox overflow into {@link RaidRecoveryStore}.
 */
public final class RaidArtifactExchangeService {
    public enum RewardOutcome {
        OK,
        EXPLICIT_REJECTED,
        OUTCOME_UNKNOWN
    }

    public record AppraisalSummary(int itemCount, long totalMinor, long totalCoins, boolean overflow) {
        public AppraisalSummary(int itemCount, long totalMinor, long totalCoins) {
            this(itemCount, totalMinor, totalCoins, false);
        }
    }

    private record PlannedSlot(int storageIndex, boolean offHand, ItemStack snapshot) {}

    interface ExchangeGateway {
        CompletableFuture<RewardOutcome> postSourceRewardAsync(
                UUID playerId, String currencyId, long minorAmount, String idempotencyKey);
    }

    private final JavaPlugin plugin;
    private final RaidConfig config;
    private final RaidWorldService worldService;
    private final RaidRunService runService;
    private final RaidMailboxFallback mailboxFallback;
    private final ExchangeGateway gateway;
    private final Logger logger;
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();

    public RaidArtifactExchangeService(
            JavaPlugin plugin,
            RaidConfig config,
            RaidWorldService worldService,
            RaidRunService runService,
            RaidMailboxFallback mailboxFallback) {
        this(plugin, config, worldService, runService, mailboxFallback, null);
    }

    RaidArtifactExchangeService(
            JavaPlugin plugin,
            RaidConfig config,
            RaidWorldService worldService,
            RaidRunService runService,
            RaidMailboxFallback mailboxFallback,
            ExchangeGateway gateway) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.worldService = Objects.requireNonNull(worldService, "worldService");
        this.runService = Objects.requireNonNull(runService, "runService");
        this.mailboxFallback = Objects.requireNonNull(mailboxFallback, "mailboxFallback");
        this.gateway = gateway;
        this.logger = plugin.getLogger();
    }

    public AppraisalSummary summarizeCarriedExtracted(Player player) {
        if (player == null || player.getInventory() == null) {
            return new AppraisalSummary(0, 0L, 0L, false);
        }
        int count = 0;
        long totalMinor = 0L;
        boolean overflow = false;
        PlayerInventory inv = player.getInventory();
        ItemStack[] storage = inv.getStorageContents();
        if (storage != null) {
            for (ItemStack s : storage) {
                long unit = RaidArtifactItems.appraiseExtractedUnitMinor(s);
                if (unit > 0L) {
                    int amt = Math.max(1, s.getAmount());
                    count += amt;
                    try {
                        totalMinor = Math.addExact(totalMinor, Math.multiplyExact(unit, (long) amt));
                    } catch (ArithmeticException ex) {
                        overflow = true;
                        totalMinor = Long.MAX_VALUE;
                    }
                }
            }
        }
        ItemStack off = inv.getItemInOffHand();
        long offUnit = RaidArtifactItems.appraiseExtractedUnitMinor(off);
        if (offUnit > 0L) {
            int amt = Math.max(1, off.getAmount());
            count += amt;
            try {
                totalMinor = Math.addExact(totalMinor, Math.multiplyExact(offUnit, (long) amt));
            } catch (ArithmeticException ex) {
                overflow = true;
                totalMinor = Long.MAX_VALUE;
            }
        }
        long minorPerCoin = Math.max(1L, config.minorPerCoin());
        long coins = overflow ? Long.MAX_VALUE : (totalMinor / minorPerCoin);
        return new AppraisalSummary(count, totalMinor, coins, overflow);
    }

    public boolean isInFlight(UUID playerId) {
        return playerId != null && inFlight.containsKey(playerId);
    }

    public void exchangeAllExtracted(Player player) {
        exchangeAllExtracted(player, null);
    }

    public void exchangeAllExtracted(Player player, Runnable onComplete) {
        if (player == null) {
            runOnMainSafe(onComplete);
            return;
        }
        UUID uuid = player.getUniqueId();
        if (worldService.isInRaid(player) || runService.isActiveParticipant(uuid)) {
            player.sendMessage("§cレイド内では鑑定換金できません（脱出後にロビーからご利用ください）。");
            runOnMainSafe(onComplete);
            return;
        }
        if (inFlight.putIfAbsent(uuid, Boolean.TRUE) != null) {
            player.sendMessage("§e換金処理中です…");
            runOnMainSafe(onComplete);
            return;
        }
        boolean asyncDispatched = false;
        List<ItemStack> consumed = new ArrayList<>();
        String idem = "raid:exchange:" + uuid + ":" + UUID.randomUUID();
        try {
            PlayerInventory inv = player.getInventory();
            if (inv == null) return;

            // Phase 1: Scan & pre-validate totalMinor before removing ANY slot.
            List<PlannedSlot> planned = new ArrayList<>();
            long totalMinor = 0L;
            int itemCount = 0;
            ItemStack[] storage = inv.getStorageContents();
            if (storage != null) {
                for (int i = 0; i < storage.length; i++) {
                    ItemStack s = storage[i];
                    long unit = RaidArtifactItems.appraiseExtractedUnitMinor(s);
                    if (unit > 0L) {
                        int amt = Math.max(1, s.getAmount());
                        totalMinor = Math.addExact(totalMinor, Math.multiplyExact(unit, (long) amt));
                        itemCount = Math.addExact(itemCount, amt);
                        planned.add(new PlannedSlot(i, false, s.clone()));
                    }
                }
            }
            ItemStack off = inv.getItemInOffHand();
            long offUnit = RaidArtifactItems.appraiseExtractedUnitMinor(off);
            if (offUnit > 0L) {
                int amt = Math.max(1, off.getAmount());
                totalMinor = Math.addExact(totalMinor, Math.multiplyExact(offUnit, (long) amt));
                itemCount = Math.addExact(itemCount, amt);
                planned.add(new PlannedSlot(-1, true, off.clone()));
            }
            if (planned.isEmpty() || totalMinor <= 0L) {
                player.sendMessage("§e換金可能な脱出済み鑑定お宝を所持していません。");
                return;
            }

            // Phase 2: Consume pre-validated slots atomically without throw risk.
            for (PlannedSlot slot : planned) {
                if (slot.offHand()) {
                    inv.setItemInOffHand(null);
                } else {
                    inv.setItem(slot.storageIndex(), null);
                }
                consumed.add(slot.snapshot());
            }

            String currencyId = config.entryCurrencyId();
            long finalMinor = totalMinor;
            int finalCount = itemCount;
            CompletableFuture<RewardOutcome> future =
                    postRewardAsync(uuid, currencyId, finalMinor, idem);
            if (future == null) {
                restoreOrMail(player, consumed, idem);
                player.sendMessage("§c経済システム（FuguCore）が稼働していないため換金を中断し、品物を返却しました。");
                return;
            }
            asyncDispatched = true;
            future.whenComplete((outcome, err) -> {
                Runnable finish = () -> {
                    try {
                        if (err == null && outcome == RewardOutcome.OK) {
                            if (player.isOnline()) {
                                long coins = finalMinor / Math.max(1L, config.minorPerCoin());
                                NumberFormat nf = NumberFormat.getIntegerInstance(Locale.US);
                                player.sendMessage("§a[レイド鑑定換金] §f" + finalCount + " 点 §7→ §6+¥" + nf.format(coins) + " ふぐコイン");
                                if (player.getLocation() != null && player.getWorld() != null) {
                                    try {
                                        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.3f);
                                    } catch (Throwable ignored) {}
                                }
                            }
                        } else if (err == null && outcome == RewardOutcome.EXPLICIT_REJECTED) {
                            restoreOrMail(player, consumed, idem);
                            if (player.isOnline()) {
                                player.sendMessage("§cコイン付与が拒否されたため鑑定品を返却しました。");
                            }
                        } else {
                            // OUTCOME_UNKNOWN / exception / timeout: never return items to prevent double-minting.
                            logger.log(
                                    Level.SEVERE,
                                    "CRITICAL: Raid artifact exchange outcome unknown — holding items to prevent double-minting."
                                            + " player=" + uuid + " idem=" + idem
                                            + " minor=" + finalMinor + " count=" + finalCount,
                                    err);
                            if (player.isOnline()) {
                                player.sendMessage(
                                        "§e[重要] 換金通信の結果が不明（タイムアウト等）のため、二重付与防止として鑑定品を自動返却しません。取引ID: §f"
                                                + idem + " §eを管理者へお伝えください。");
                            }
                        }
                    } finally {
                        inFlight.remove(uuid);
                        runCallbackInline(onComplete);
                    }
                };
                if (Bukkit.getServer() == null) {
                    inFlight.remove(uuid);
                    return;
                }
                if (!Bukkit.isPrimaryThread()) {
                    if (plugin.isEnabled() && Bukkit.getScheduler() != null) {
                        Bukkit.getScheduler().runTask(plugin, finish);
                    } else {
                        inFlight.remove(uuid);
                    }
                    return;
                }
                finish.run();
            });
        } catch (ArithmeticException ex) {
            if (!consumed.isEmpty()) {
                restoreOrMail(player, consumed, idem);
            }
            player.sendMessage("§c換金額が上限を超えています（所持品は保護されました）。");
        } finally {
            if (!asyncDispatched) {
                inFlight.remove(uuid);
                runOnMainSafe(onComplete);
            }
        }
    }

    private void runOnMainSafe(Runnable callback) {
        if (callback == null || Bukkit.getServer() == null) {
            return;
        }
        if (!Bukkit.isPrimaryThread()) {
            if (plugin.isEnabled() && Bukkit.getScheduler() != null) {
                Bukkit.getScheduler().runTask(plugin, () -> runCallbackInline(callback));
            }
            return;
        }
        runCallbackInline(callback);
    }

    private void runCallbackInline(Runnable callback) {
        if (callback == null) {
            return;
        }
        try {
            callback.run();
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "RaidArtifactExchangeService onComplete error", ex);
        }
    }

    private CompletableFuture<RewardOutcome> postRewardAsync(
            UUID uuid, String currencyId, long minor, String idem) {
        if (gateway != null) {
            return gateway.postSourceRewardAsync(uuid, currencyId, minor, idem);
        }
        if (Bukkit.getServer() == null || Bukkit.getPluginManager() == null) return null;
        Plugin core = Bukkit.getPluginManager().getPlugin("FuguCore");
        if (core == null || !core.isEnabled()) return null;
        try {
            return CoreBridge.postRewardAsync(uuid, currencyId, minor, idem, logger);
        } catch (LinkageError | RuntimeException ex) {
            logger.log(Level.WARNING, "Artifact exchange CoreBridge error", ex);
            return CompletableFuture.completedFuture(RewardOutcome.OUTCOME_UNKNOWN);
        }
    }

    private void restoreOrMail(Player player, List<ItemStack> items, String idemPrefix) {
        UUID uuid = player.getUniqueId();
        List<ItemStack> toDeliverExternally = new ArrayList<>();
        for (ItemStack item : items) {
            if (item == null || item.getType().isAir()) continue;
            if (player.isOnline() && player.getInventory() != null) {
                Map<Integer, ItemStack> left = player.getInventory().addItem(item.clone());
                for (ItemStack overflow : left.values()) {
                    if (overflow != null && !overflow.getType().isAir()) {
                        toDeliverExternally.add(overflow.clone());
                    }
                }
            } else {
                toDeliverExternally.add(item.clone());
            }
        }
        if (toDeliverExternally.isEmpty()) {
            return;
        }
        List<RaidRecoveryStore.StoredPendingItem> fallbackRecovery = new ArrayList<>();
        List<ItemStack> unserializableItems = new ArrayList<>();
        List<ItemStack> safeDropFallback = new ArrayList<>();
        int idx = 0;
        for (ItemStack pending : toDeliverExternally) {
            String mailKey = idemPrefix + "-ret-" + (idx++);
            int amt = Math.max(1, pending.getAmount());
            String b64 = serializeSafe(pending);
            if (b64 == null) {
                unserializableItems.add(pending);
                continue;
            }
            RaidMailboxFallback.DeliveryOutcome mailOutcome =
                    mailboxFallback.deliverByKey(uuid, mailKey, b64, amt);
            if (mailOutcome == RaidMailboxFallback.DeliveryOutcome.DELIVERED) {
                continue;
            }
            boolean outcomeUnknown = mailOutcome == RaidMailboxFallback.DeliveryOutcome.OUTCOME_UNKNOWN;
            fallbackRecovery.add(
                    new RaidRecoveryStore.StoredPendingItem(
                            mailKey, b64, amt, outcomeUnknown, true, 0));
            if (!outcomeUnknown) {
                safeDropFallback.add(pending);
            }
        }
        if (!fallbackRecovery.isEmpty()) {
            boolean persisted = runService.persistOverworldRecoveryItems(uuid, idemPrefix, fallbackRecovery);
            if (!persisted) {
                logger.severe(
                        "CRITICAL: Failed persisting undelivered exchange rollback items into pending-recoveries.yml for player="
                                + uuid + " idem=" + idemPrefix);
                dropIfOnline(player, safeDropFallback);
            }
        }
        dropIfOnline(player, unserializableItems);
    }

    private String serializeSafe(ItemStack item) {
        try {
            return Base64.getEncoder().encodeToString(item.serializeAsBytes());
        } catch (RuntimeException | LinkageError ex) {
            logger.log(Level.SEVERE, "Failed serializing artifact for recovery fallback", ex);
            return null;
        }
    }

    private static void dropIfOnline(Player player, List<ItemStack> items) {
        if (items.isEmpty() || !player.isOnline() || player.getWorld() == null || player.getLocation() == null) {
            return;
        }
        for (ItemStack s : items) {
            try {
                player.getWorld().dropItemNaturally(player.getLocation(), s.clone());
            } catch (Throwable ignored) {}
        }
    }

    private static final class CoreBridge {
        private CoreBridge() {}

        static CompletableFuture<RewardOutcome> postRewardAsync(
                UUID uuid, String currencyId, long minor, String idem, Logger logger) {
            RegisteredServiceProvider<dev.fugu.api.control.ControlPlaneService> ctlRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.control.ControlPlaneService.class);
            RegisteredServiceProvider<dev.fugu.api.currency.CurrencyService> curRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.currency.CurrencyService.class);
            if (ctlRsp == null || curRsp == null) return null;
            var status = ctlRsp.getProvider().status();
            if (status.errorCode() != dev.fugu.contracts.error.FuguErrorCode.OK
                    || status.localState() != dev.fugu.contracts.state.CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                return null;
            }
            Optional<dev.fugu.contracts.control.ControlContext> ctx = status.adoptedContext();
            var req = new dev.fugu.api.currency.CurrencyService.PostingRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey(idem),
                    new dev.fugu.contracts.ids.PlayerId(uuid.toString()),
                    new dev.fugu.contracts.ids.AccountId("unused:source"),
                    dev.fugu.contracts.money.Money.ofMinor(new dev.fugu.contracts.ids.CurrencyId(currencyId), minor),
                    ctx.get(),
                    "raid_artifact_exchange");
            return curRsp.getProvider()
                    .postSourceRewardAsync(req)
                    .orTimeout(5, TimeUnit.SECONDS)
                    .handle((res, ex) -> {
                        if (ex != null) {
                            logger.log(Level.WARNING, "Exchange postSourceRewardAsync failed/timed out player=" + uuid, ex);
                            return RewardOutcome.OUTCOME_UNKNOWN;
                        }
                        return classifyRewardOutcome(res != null ? res.errorCode() : null, null);
                    });
        }
    }

    static RewardOutcome classifyRewardOutcome(
            dev.fugu.contracts.error.FuguErrorCode code, Throwable ex) {
        if (ex != null || code == null) {
            return RewardOutcome.OUTCOME_UNKNOWN;
        }
        if (code == dev.fugu.contracts.error.FuguErrorCode.OK) {
            return RewardOutcome.OK;
        }
        if (code == dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN
                || code == dev.fugu.contracts.error.FuguErrorCode.INTERNAL) {
            return RewardOutcome.OUTCOME_UNKNOWN;
        }
        // STALE_CONTROL_EPOCH is a pre-commit fence rejection (unminted), so return items immediately.
        return RewardOutcome.EXPLICIT_REJECTED;
    }

}
