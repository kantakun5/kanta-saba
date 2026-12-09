package dev.fugu.raid;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Fail-closed non-blocking high-stakes SINK entry billing and tier cooldown service backed by
 * {@code FuguCore} {@code CurrencyService}, with party preflight, atomic compensation refund on
 * explicit failure or {@code COMMIT_UNKNOWN}/timeout, and idempotent cancellation refunds.
 */
public final class RaidEntryBillingService {
    public enum PostingOutcome {
        COMMITTED,
        EXPLICIT_REJECTED,
        OUTCOME_UNKNOWN
    }

    public record ChargeResult(boolean ok, String reason) {
        public static ChargeResult success() {
            return new ChargeResult(true, "");
        }

        public static ChargeResult reject(String reason) {
            return new ChargeResult(false, reason);
        }
    }

    private record ChargedRun(
            String runId,
            RaidTier tier,
            String currencyId,
            long minorCost,
            Set<UUID> chargedPlayers) {}

    interface BillingGateway {
        boolean isEconomyActive();

        CompletableFuture<Long> getBalanceMinorAsync(UUID playerId, String currencyId);

        CompletableFuture<PostingOutcome> postSinkChargeAsync(
                UUID playerId,
                String currencyId,
                long minorCost,
                String idempotencyKey,
                String reason);

        CompletableFuture<PostingOutcome> postSourceRefundAsync(
                UUID playerId,
                String currencyId,
                long minorAmount,
                String idempotencyKey,
                String reason);
    }

    private final RaidConfig config;
    private final RaidStatsStore statsStore;
    private final Logger logger;
    private final BillingGateway gateway;
    private final LongSupplier epochMsClock;
    private final Map<String, ChargedRun> activeChargesByRun = new ConcurrentHashMap<>();
    private final Set<String> issuedRefundKeys = ConcurrentHashMap.newKeySet();

    public RaidEntryBillingService(JavaPlugin plugin, RaidConfig config, RaidStatsStore statsStore) {
        this(
                config,
                statsStore,
                Objects.requireNonNull(plugin, "plugin").getLogger(),
                null,
                System::currentTimeMillis);
    }

    RaidEntryBillingService(
            RaidConfig config,
            RaidStatsStore statsStore,
            Logger logger,
            BillingGateway gateway,
            LongSupplier epochMsClock) {
        this.config = Objects.requireNonNull(config, "config");
        this.statsStore = statsStore;
        this.logger = Objects.requireNonNull(logger, "logger");
        this.gateway = gateway;
        this.epochMsClock = Objects.requireNonNull(epochMsClock, "epochMsClock");
    }

    public boolean requiresCharge(RaidTier tier) {
        return config.entryChargeEnabled()
                && tier != null
                && tier.entryCostCoins() > 0L
                && config.minorPerCoin() > 0L;
    }

    public CompletableFuture<Long> fetchBalanceMinorAsync(UUID playerId) {
        if (playerId == null) {
            return CompletableFuture.completedFuture(-1L);
        }
        if (gateway == null && !isEconomyAvailable()) {
            return CompletableFuture.completedFuture(-1L);
        }
        return queryBalanceMinorAsync(playerId, config.entryCurrencyId());
    }

    public boolean isChargedForRun(String runId, UUID playerId) {
        if (runId == null || playerId == null) {
            return false;
        }
        ChargedRun charged = activeChargesByRun.get(runId);
        if (charged == null) {
            return false;
        }
        synchronized (charged) {
            return charged.chargedPlayers().contains(playerId);
        }
    }

    /**
     * Validates local tier cooldowns and economy availability without blocking.
     */
    public ChargeResult checkLocalCooldownAndEconomy(RaidTier tier, List<UUID> participantIds) {
        if (tier == null || participantIds == null || participantIds.isEmpty()) {
            return ChargeResult.reject("§c出撃パラメータが無効です。");
        }
        long nowMs = epochMsClock.getAsLong();
        if (config.entryCooldownEnabled() && statsStore != null) {
            for (UUID memberId : participantIds) {
                long remSec = statsStore.cooldownRemainingSeconds(memberId, tier, nowMs);
                if (remSec > 0L) {
                    String name = resolvePlayerName(memberId);
                    return ChargeResult.reject(
                            "§c" + name + " は " + tier.displayName() + " のクールダウン中です（残り " + formatTime(remSec) + "）。");
                }
            }
        }
        if (!config.entryChargeEnabled()) {
            return ChargeResult.success();
        }
        long minorCost;
        try {
            minorCost = Math.multiplyExact(tier.entryCostCoins(), config.minorPerCoin());
        } catch (ArithmeticException ex) {
            return ChargeResult.reject("§c入場料計算が上限を超えました。");
        }
        if (minorCost > 0L && !isEconomyAvailable()) {
            return ChargeResult.reject("§c経済システム（FuguCore）が稼働していないため出撃できません（課金停止）。");
        }
        return ChargeResult.success();
    }

    /**
     * Non-blocking preflight and sequential SINK charge for party/solo run startup.
     */
    public CompletableFuture<ChargeResult> preflightAndChargeAsync(
            String runId, RaidTier tier, List<UUID> participantIds) {
        if (runId == null || runId.isBlank() || tier == null || participantIds == null || participantIds.isEmpty()) {
            return CompletableFuture.completedFuture(ChargeResult.reject("§c出撃パラメータが無効です。"));
        }
        ChargeResult localCheck = checkLocalCooldownAndEconomy(tier, participantIds);
        if (!localCheck.ok()) {
            return CompletableFuture.completedFuture(localCheck);
        }
        if (!config.entryChargeEnabled()) {
            return CompletableFuture.completedFuture(ChargeResult.success());
        }
        String currencyId = config.entryCurrencyId();
        long minorCost;
        try {
            minorCost = Math.multiplyExact(tier.entryCostCoins(), config.minorPerCoin());
        } catch (ArithmeticException ex) {
            return CompletableFuture.completedFuture(ChargeResult.reject("§c入場料計算が上限を超えました。"));
        }
        if (minorCost <= 0L) {
            return CompletableFuture.completedFuture(ChargeResult.success());
        }
        List<UUID> members = List.copyOf(new LinkedHashSet<>(participantIds));
        return verifyAllBalancesAsync(members, 0, currencyId, minorCost, tier)
                .thenCompose(balanceCheck -> {
                    if (!balanceCheck.ok()) {
                        return CompletableFuture.completedFuture(balanceCheck);
                    }
                    List<UUID> refundCandidates = Collections.synchronizedList(new ArrayList<>());
                    String chargeReason = "raid_entry_" + tier.name().toLowerCase(Locale.ROOT);
                    return chargeMembersSequentiallyAsync(
                            runId, tier, currencyId, minorCost, chargeReason, members, 0, refundCandidates);
                });
    }

    /**
     * Non-blocking cooldown + preflight + SINK charge for mid-run {@code /raid join}.
     */
    public CompletableFuture<ChargeResult> chargeSingleForActiveJoinAsync(
            String runId, RaidTier tier, UUID playerId) {
        if (runId == null || runId.isBlank() || tier == null || playerId == null) {
            return CompletableFuture.completedFuture(ChargeResult.reject("§c参加パラメータが無効です。"));
        }
        List<UUID> single = List.of(playerId);
        ChargeResult localCheck = checkLocalCooldownAndEconomy(tier, single);
        if (!localCheck.ok()) {
            return CompletableFuture.completedFuture(localCheck);
        }
        if (!config.entryChargeEnabled()) {
            return CompletableFuture.completedFuture(ChargeResult.success());
        }
        String currencyId = config.entryCurrencyId();
        long minorCost;
        try {
            minorCost = Math.multiplyExact(tier.entryCostCoins(), config.minorPerCoin());
        } catch (ArithmeticException ex) {
            return CompletableFuture.completedFuture(ChargeResult.reject("§c入場料計算が上限を超えました。"));
        }
        if (minorCost <= 0L) {
            return CompletableFuture.completedFuture(ChargeResult.success());
        }
        return verifyAllBalancesAsync(single, 0, currencyId, minorCost, tier)
                .thenCompose(balanceCheck -> {
                    if (!balanceCheck.ok()) {
                        return CompletableFuture.completedFuture(balanceCheck);
                    }
                    String idem = "raid:entry:" + runId + ":" + playerId;
                    String reason = "raid_join_" + tier.name().toLowerCase(Locale.ROOT);
                    return executeSinkChargeAsync(playerId, currencyId, minorCost, idem, reason)
                            .thenApply(outcome -> {
                                if (outcome == PostingOutcome.COMMITTED) {
                                    return ChargeResult.success();
                                }
                                if (outcome == PostingOutcome.OUTCOME_UNKNOWN) {
                                    logger.log(
                                            Level.WARNING,
                                            "AUDIT CRITICAL [OUTCOME_UNKNOWN] Active /raid join SINK charge outcome unknown; automatic refund withheld to prevent currency minting."
                                                    + " player=" + playerId
                                                    + " runId=" + runId
                                                    + " idem=" + idem
                                                    + " minor=" + minorCost);
                                    return ChargeResult.reject(
                                            "§c参加決済がタイムアウト・結果不明となったため参加を中止しました（二重返金防止のため自動返金は行いません）。取引ID: §f"
                                                    + idem + " §cを管理者へお伝えください。");
                                }
                                return ChargeResult.reject("§c参加料の決済に失敗したため参加を中止しました。");
                            });
                });
    }

    private CompletableFuture<ChargeResult> verifyAllBalancesAsync(
            List<UUID> members, int index, String currencyId, long minorCost, RaidTier tier) {
        if (index >= members.size()) {
            return CompletableFuture.completedFuture(ChargeResult.success());
        }
        UUID memberId = members.get(index);
        return queryBalanceMinorAsync(memberId, currencyId)
                .thenCompose(bal -> {
                    if (bal < 0L) {
                        return CompletableFuture.completedFuture(
                                ChargeResult.reject("§c残高確認に失敗したため出撃を中断しました: " + resolvePlayerName(memberId)));
                    }
                    if (bal < minorCost) {
                        NumberFormat nf = NumberFormat.getIntegerInstance(Locale.US);
                        return CompletableFuture.completedFuture(
                                ChargeResult.reject(
                                        "§c" + resolvePlayerName(memberId) + " の所持金が不足しています（必要: ¥"
                                                + nf.format(tier.entryCostCoins()) + "）。"));
                    }
                    return verifyAllBalancesAsync(members, index + 1, currencyId, minorCost, tier);
                });
    }

    private CompletableFuture<ChargeResult> chargeMembersSequentiallyAsync(
            String runId,
            RaidTier tier,
            String currencyId,
            long minorCost,
            String chargeReason,
            List<UUID> members,
            int index,
            List<UUID> refundCandidates) {
        if (index >= members.size()) {
            activeChargesByRun.put(
                    runId,
                    new ChargedRun(runId, tier, currencyId, minorCost, new LinkedHashSet<>(refundCandidates)));
            return CompletableFuture.completedFuture(ChargeResult.success());
        }
        UUID memberId = members.get(index);
        String idem = "raid:entry:" + runId + ":" + memberId;
        return executeSinkChargeAsync(memberId, currencyId, minorCost, idem, chargeReason)
                .thenCompose(outcome -> {
                    if (outcome == PostingOutcome.COMMITTED) {
                        refundCandidates.add(memberId);
                        return chargeMembersSequentiallyAsync(
                                runId, tier, currencyId, minorCost, chargeReason, members, index + 1, refundCandidates);
                    }
                    boolean unknown = outcome == PostingOutcome.OUTCOME_UNKNOWN;
                    // Only previously COMMITTED members are eligible for automatic refund.
                    // An OUTCOME_UNKNOWN member must NEVER receive an unconditional refund.
                    List<UUID> toRefund;
                    synchronized (refundCandidates) {
                        toRefund = List.copyOf(refundCandidates);
                    }
                    for (UUID target : toRefund) {
                        issueIdempotentRefund(
                                target,
                                currencyId,
                                minorCost,
                                "raid:entry_refund:" + runId + ":" + target,
                                unknown ? "raid_entry_prior_committed_refund" : "raid_entry_abort_refund");
                    }
                    if (unknown) {
                        logger.log(
                                Level.WARNING,
                                "AUDIT CRITICAL [OUTCOME_UNKNOWN] Party raid entry SINK charge outcome unknown; automatic refund withheld for unknown member (prior committed refunded="
                                        + toRefund.size() + ")."
                                        + " member=" + memberId
                                        + " runId=" + runId
                                        + " idem=" + idem
                                        + " minor=" + minorCost);
                        if (Bukkit.getServer() != null) {
                            Player unknownPlayer = Bukkit.getPlayer(memberId);
                            if (unknownPlayer != null && unknownPlayer.isOnline()) {
                                unknownPlayer.sendMessage(
                                        "§e[重要] 入場料決済の結果が不明（タイムアウト等）のため、二重返金防止として自動返金は行われていません。取引ID: §f"
                                                + idem + " §eを管理者へお伝えください。");
                            }
                        }
                        return CompletableFuture.completedFuture(
                                ChargeResult.reject(
                                        "§c" + resolvePlayerName(memberId) + " の入場決済が結果不明となったため出撃を中止しました（決済完了済みメンバーのみ返金済み・取引ID: §f"
                                                + idem + "§c）。"));
                    }
                    return CompletableFuture.completedFuture(
                            ChargeResult.reject("§c入場料の決済に失敗したため決済済みメンバーへ自動返金し、出撃を中止しました。"));
                });
    }

    /** Idempotently refunds all unconfirmed charges for {@code runId} (safe on shutdown/end/build-abort). */
    public void refundRun(String runId, String reason) {
        if (runId == null || runId.isBlank()) return;
        ChargedRun charged = activeChargesByRun.remove(runId);
        if (charged == null) {
            return;
        }
        List<UUID> snapshot;
        synchronized (charged) {
            snapshot = List.copyOf(charged.chargedPlayers());
            charged.chargedPlayers().clear();
        }
        for (UUID uuid : snapshot) {
            issueIdempotentRefund(
                    uuid,
                    charged.currencyId(),
                    charged.minorCost(),
                    "raid:entry_refund:" + runId + ":" + uuid,
                    reason);
        }
    }

    /** Refunds one specific pending starter before build completion (e.g. /raid leave while STARTING). */
    public void refundPendingStarter(String runId, UUID uuid) {
        if (runId == null || uuid == null) return;
        ChargedRun charged = activeChargesByRun.get(runId);
        if (charged == null) return;
        boolean removed;
        synchronized (charged) {
            removed = charged.chargedPlayers().remove(uuid);
        }
        if (removed) {
            issueIdempotentRefund(
                    uuid,
                    charged.currencyId(),
                    charged.minorCost(),
                    "raid:entry_refund:" + runId + ":" + uuid,
                    "raid_entry_starter_cancel");
        }
    }

    /** Directly issues an idempotent refund for a single player whose ACTIVE join entry failed/aborted. */
    public void refundDirect(String runId, UUID uuid, RaidTier tier, String reason) {
        if (runId == null || runId.isBlank() || uuid == null || tier == null || !requiresCharge(tier)) {
            return;
        }
        long minorCost;
        try {
            minorCost = Math.multiplyExact(tier.entryCostCoins(), config.minorPerCoin());
        } catch (ArithmeticException ex) {
            return;
        }
        if (minorCost <= 0L) {
            return;
        }
        issueIdempotentRefund(
                uuid,
                config.entryCurrencyId(),
                minorCost,
                "raid:entry_refund:" + runId + ":" + uuid,
                reason);
    }

    /**
     * Finalizes billing when participants actually enter: records cooldowns/starts in a single batch
     * save and refunds any absent charged starter.
     */
    public void confirmEnteredAndRefundAbsent(
            String runId, RaidTier tier, List<UUID> enteredIds) {
        if (runId == null) return;
        long nowMs = epochMsClock.getAsLong();
        ChargedRun charged = activeChargesByRun.remove(runId);
        Set<UUID> enteredSet = enteredIds == null ? Set.of() : Set.copyOf(enteredIds);
        if (charged != null) {
            List<UUID> snapshot;
            synchronized (charged) {
                snapshot = List.copyOf(charged.chargedPlayers());
                charged.chargedPlayers().clear();
            }
            for (UUID id : snapshot) {
                if (!enteredSet.contains(id)) {
                    issueIdempotentRefund(
                            id,
                            charged.currencyId(),
                            charged.minorCost(),
                            "raid:entry_refund:" + runId + ":" + id,
                            "raid_entry_not_entered");
                }
            }
        }
        if (statsStore != null && !enteredSet.isEmpty()) {
            Map<UUID, String> names = new LinkedHashMap<>(enteredSet.size());
            for (UUID id : enteredSet) {
                names.put(id, resolvePlayerName(id));
            }
            statsStore.recordEnteredBatch(names, tier, nowMs, config.entryCooldownEnabled());
        }
    }

    /** Records cooldown and run start in 1 save for a late {@code /raid join} entrant. */
    public void recordJoinedPlayerEntered(UUID playerId, String playerName, RaidTier tier) {
        if (statsStore == null || playerId == null) {
            return;
        }
        statsStore.recordRunStartedWithCooldown(
                playerId, playerName, tier, epochMsClock.getAsLong(), config.entryCooldownEnabled());
    }

    private void issueIdempotentRefund(
            UUID uuid, String currencyId, long minor, String idem, String reason) {
        if (!issuedRefundKeys.add(idem)) {
            return;
        }
        executeRefundAsync(uuid, currencyId, minor, idem, reason);
    }

    private String resolvePlayerName(UUID uuid) {
        if (Bukkit.getServer() != null) {
            Player p = Bukkit.getPlayer(uuid);
            if (p != null) return p.getName();
        }
        return RaidLobbyService.resolvePlayerName(uuid);
    }

    private static String formatTime(long totalSec) {
        long m = totalSec / 60L;
        long s = totalSec % 60L;
        return m > 0 ? m + "分" + s + "秒" : s + "秒";
    }

    private boolean isEconomyAvailable() {
        if (gateway != null) { return gateway.isEconomyActive(); }
        if (Bukkit.getServer() == null || Bukkit.getPluginManager() == null) return false;
        Plugin core = Bukkit.getPluginManager().getPlugin("FuguCore");
        if (core == null || !core.isEnabled()) return false;
        try {
            return CoreBridge.isActive();
        } catch (LinkageError | RuntimeException ex) {
            return false;
        }
    }

    private CompletableFuture<Long> queryBalanceMinorAsync(UUID uuid, String currencyId) {
        if (gateway != null) {
            try {
                CompletableFuture<Long> fut = gateway.getBalanceMinorAsync(uuid, currencyId);
                return fut != null ? fut : CompletableFuture.completedFuture(-1L);
            } catch (RuntimeException | LinkageError ex) {
                return CompletableFuture.completedFuture(-1L);
            }
        }
        return CompletableFuture.supplyAsync(() -> {
            try {
                return CoreBridge.getBalanceMinor(uuid, currencyId);
            } catch (LinkageError | RuntimeException ex) {
                logger.log(Level.WARNING, "FuguCore balance query failed player=" + uuid, ex);
                return -1L;
            }
        });
    }

    private CompletableFuture<PostingOutcome> executeSinkChargeAsync(
            UUID uuid, String currencyId, long minor, String idem, String reason) {
        if (gateway != null) {
            try {
                CompletableFuture<PostingOutcome> fut =
                        gateway.postSinkChargeAsync(uuid, currencyId, minor, idem, reason);
                return fut != null ? fut : CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            } catch (RuntimeException | LinkageError ex) {
                return CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            }
        }
        try {
            return CoreBridge.postSinkAsync(uuid, currencyId, minor, idem, reason, logger);
        } catch (LinkageError | RuntimeException ex) {
            logger.log(Level.WARNING, "FuguCore sink charge failed player=" + uuid, ex);
            return CompletableFuture.completedFuture(PostingOutcome.EXPLICIT_REJECTED);
        }
    }

    private void executeRefundAsync(
            UUID uuid, String currencyId, long minor, String idem, String reason) {
        CompletableFuture<PostingOutcome> fut;
        if (gateway != null) {
            try {
                fut = gateway.postSourceRefundAsync(uuid, currencyId, minor, idem, reason);
            } catch (RuntimeException | LinkageError ex) {
                fut = CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            }
        } else {
            try {
                fut = CoreBridge.postRefundAsync(uuid, currencyId, minor, idem, reason, logger);
            } catch (LinkageError | RuntimeException ex) {
                logger.log(Level.SEVERE, "FuguCore entry refund failed player=" + uuid + " idem=" + idem, ex);
                fut = CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            }
        }
        if (fut == null) {
            logger.severe("CRITICAL: Entry fee refund returned null future player=" + uuid + " key=" + idem);
            return;
        }
        fut.whenComplete((outcome, err) -> {
            if (err != null || outcome != PostingOutcome.COMMITTED) {
                logger.severe(
                        "CRITICAL: Entry fee refund outcome=" + outcome + " err=" + err
                                + " player=" + uuid + " key=" + idem + " minor=" + minor);
            }
        });
    }

    private static final class CoreBridge {
        private CoreBridge() {}

        static boolean isActive() {
            RegisteredServiceProvider<dev.fugu.api.control.ControlPlaneService> ctlRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.control.ControlPlaneService.class);
            RegisteredServiceProvider<dev.fugu.api.currency.CurrencyService> curRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.currency.CurrencyService.class);
            if (ctlRsp == null || curRsp == null) return false;
            var status = ctlRsp.getProvider().status();
            return status.errorCode() == dev.fugu.contracts.error.FuguErrorCode.OK
                    && status.localState() == dev.fugu.contracts.state.CoreLocalState.ACTIVE
                    && status.adoptedContext().isPresent();
        }

        private static Optional<dev.fugu.contracts.control.ControlContext> ctx() {
            RegisteredServiceProvider<dev.fugu.api.control.ControlPlaneService> ctlRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.control.ControlPlaneService.class);
            if (ctlRsp == null) return Optional.empty();
            var status = ctlRsp.getProvider().status();
            if (status.errorCode() != dev.fugu.contracts.error.FuguErrorCode.OK
                    || status.localState() != dev.fugu.contracts.state.CoreLocalState.ACTIVE) return Optional.empty();
            return status.adoptedContext();
        }

        static long getBalanceMinor(UUID uuid, String currencyId) {
            RegisteredServiceProvider<dev.fugu.api.currency.CurrencyService> curRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.currency.CurrencyService.class);
            Optional<dev.fugu.contracts.control.ControlContext> context = ctx();
            if (curRsp == null || context.isEmpty()) return -1L;
            var res = curRsp.getProvider().getBalance(
                    new dev.fugu.api.currency.CurrencyService.BalanceRequest(
                            new dev.fugu.contracts.ids.PlayerId(uuid.toString()),
                            new dev.fugu.contracts.ids.CurrencyId(currencyId),
                            context.get()));
            if (res == null || res.errorCode() != dev.fugu.contracts.error.FuguErrorCode.OK || res.balance().isEmpty()) {
                return -1L;
            }
            return res.balance().get().amountMinor();
        }

        static CompletableFuture<PostingOutcome> postSinkAsync(
                UUID uuid, String currencyId, long minor, String idem, String reason, Logger logger) {
            RegisteredServiceProvider<dev.fugu.api.currency.CurrencyService> curRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.currency.CurrencyService.class);
            Optional<dev.fugu.contracts.control.ControlContext> context = ctx();
            if (curRsp == null || context.isEmpty()) {
                return CompletableFuture.completedFuture(PostingOutcome.EXPLICIT_REJECTED);
            }
            var req = new dev.fugu.api.currency.CurrencyService.PostingRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey(idem),
                    new dev.fugu.contracts.ids.PlayerId(uuid.toString()),
                    new dev.fugu.contracts.ids.AccountId("system:sink"),
                    dev.fugu.contracts.money.Money.ofMinor(new dev.fugu.contracts.ids.CurrencyId(currencyId), minor),
                    context.get(),
                    reason);
            return curRsp.getProvider()
                    .postSinkChargeAsync(req)
                    .orTimeout(5, TimeUnit.SECONDS)
                    .handle((res, ex) -> classifyOutcome(res != null ? res.errorCode() : null, ex, uuid, logger));
        }

        static CompletableFuture<PostingOutcome> postRefundAsync(
                UUID uuid, String currencyId, long minor, String idem, String reason, Logger logger) {
            RegisteredServiceProvider<dev.fugu.api.currency.CurrencyService> curRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.currency.CurrencyService.class);
            Optional<dev.fugu.contracts.control.ControlContext> context = ctx();
            if (curRsp == null || context.isEmpty()) {
                return CompletableFuture.completedFuture(PostingOutcome.EXPLICIT_REJECTED);
            }
            var req = new dev.fugu.api.currency.CurrencyService.PostingRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey(idem),
                    new dev.fugu.contracts.ids.PlayerId(uuid.toString()),
                    new dev.fugu.contracts.ids.AccountId("unused:source"),
                    dev.fugu.contracts.money.Money.ofMinor(new dev.fugu.contracts.ids.CurrencyId(currencyId), minor),
                    context.get(),
                    reason);
            return curRsp.getProvider()
                    .postSourceRewardAsync(req)
                    .orTimeout(5, TimeUnit.SECONDS)
                    .handle((res, ex) -> classifyOutcome(res != null ? res.errorCode() : null, ex, uuid, logger));
        }

        private static PostingOutcome classifyOutcome(
                dev.fugu.contracts.error.FuguErrorCode code, Throwable ex, UUID uuid, Logger logger) {
            if (ex != null) {
                logger.log(Level.WARNING, "Currency async posting exception/timeout player=" + uuid, ex);
                return PostingOutcome.OUTCOME_UNKNOWN;
            }
            if (code == null) {
                return PostingOutcome.OUTCOME_UNKNOWN;
            }
            if (code == dev.fugu.contracts.error.FuguErrorCode.OK) {
                return PostingOutcome.COMMITTED;
            }
            if (code == dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN
                    || code == dev.fugu.contracts.error.FuguErrorCode.INTERNAL) {
                return PostingOutcome.OUTCOME_UNKNOWN;
            }
            // STALE_CONTROL_EPOCH and all other rejections are pre-commit explicit rejects (0 minor debited).
            return PostingOutcome.EXPLICIT_REJECTED;
        }
    }

    static PostingOutcome classifyOutcome(
            dev.fugu.contracts.error.FuguErrorCode code, Throwable ex, UUID uuid, Logger logger) {
        return CoreBridge.classifyOutcome(code, ex, uuid, logger);
    }
}
