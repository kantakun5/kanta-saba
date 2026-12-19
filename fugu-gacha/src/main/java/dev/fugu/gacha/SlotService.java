package dev.fugu.gacha;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * House slot (D-041 thin): hold stake → item reels → capture, or release plus (multiplier − 1).
 * The shown multiplier already includes the stake. Tickets are extras.
 * Not a full casino_wager_status FSM.
 */
public final class SlotService {
    static final String HOLD_REASON = "slot";
    private final JavaPlugin plugin;
    private final SlotReelGui reelGui;
    private final GachaPullService pullService;
    private final CasinoWagerGate dailyWagers;
    private final CurrencyId currencyId;
    private final UUID treasury;
    private final int scale;
    private final Map<UUID, PendingSpin> pendingByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, String> playerLocks = new ConcurrentHashMap<>();
    private final java.util.Set<CompletableFuture<Void>> inFlightJackpots = ConcurrentHashMap.newKeySet();
    private final Map<UUID, CasinoWireCodec.SlotView> companionViews = new ConcurrentHashMap<>();
    private volatile CasinoStatsStore statsStore;
    private volatile CasinoEventSink eventSink = CasinoEventSink.NOOP;
    private volatile GachaLedgerDb ledger;
    private volatile GachaDropPityService dropPityService;

    public SlotService(
            JavaPlugin plugin, SlotReelGui reelGui, GachaPullService pullService, CasinoWagerGate dailyWagers) {
        this.plugin = plugin;
        this.reelGui = reelGui;
        this.pullService = pullService;
        this.dailyWagers = dailyWagers;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.treasury =
                UUID.fromString(
                        plugin.getConfig()
                                .getString(
                                        "treasury-player-uuid",
                                        "00000000-0000-0000-0000-000000000001"));
        this.scale = plugin.getConfig().getInt("currency-scale", 2);
    }

    /**
     * Test-only: lock/pending lifecycle ({@code tryAcquireLock} / {@code releaseLock} /
     * {@code registerPending} / {@code finishPending} / {@code isSpinInFlight}) without a live
     * Bukkit plugin. Other methods dereference the plugin and are not safe on such an instance.
     */
    SlotService() {
        this.plugin = null;
        this.reelGui = null;
        this.pullService = null;
        this.dailyWagers = null;
        this.currencyId = new CurrencyId("fugu_coin");
        this.treasury = UUID.fromString("00000000-0000-0000-0000-000000000001");
        this.scale = 2;
    }

    public void setStatsStore(CasinoStatsStore statsStore) {
        this.statsStore = statsStore;
    }

    /** B-248: bind the authoritative ledger + pity service (inverted legs 2–5 path). */
    public void setLedger(GachaLedgerDb ledgerDb, GachaDropPityService pityService) {
        this.ledger = ledgerDb;
        this.dropPityService = pityService;
    }

    public boolean ledgerBacked() {
        return ledger != null && ledger.isOpen() && !ledger.isFailClosed();
    }

    private boolean generationValid(long rowBootGeneration) {
        if (!ledgerBacked()) {
            return false;
        }
        if (plugin instanceof FuguGachaPlugin p && p.isShuttingDown()) {
            return false;
        }
        return !plugin.isEnabled() ? false : ledger.currentBootGeneration() == rowBootGeneration;
    }

    public void setEventSink(CasinoEventSink sink) {
        this.eventSink = sink == null ? CasinoEventSink.NOOP : sink;
    }

    public boolean enabled() {
        return plugin.getConfig().getBoolean("slot-enabled", true);
    }

    public CasinoWireCodec.SlotView companionView(UUID playerId) {
        if (playerId == null) {
            return CasinoWireCodec.SlotView.IDLE;
        }
        return companionViews.getOrDefault(playerId, CasinoWireCodec.SlotView.IDLE);
    }

    /** Spins directly inside the Companion Casino UI (no chest GUI opened). */
    public void spinFromCompanion(Player player, long stakeMinor) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        spinWithShow(
                player,
                stakeMinor,
                (p, result, done) -> {
                    SlotMath.Symbol[] r = result.reels();
                    String ticketLabel = formatTicketBonusLabel(result);
                    companionViews.put(
                            playerId,
                            new CasinoWireCodec.SlotView(
                                    "SPINNING",
                                    stakeMinor,
                                    r[0].ordinal(),
                                    r[1].ordinal(),
                                    r[2].ordinal(),
                                    result.peka(),
                                    (int) result.profitMultiplier(),
                                    ticketLabel));
                    eventSink.onStateChanged(
                            playerId, result.peka() ? "⚡ GOGOランプ点灯!! 激アツ!!" : "🎰 リール回転中…");
                    long ticks = result.peka() ? 44L : 26L;
                    plugin.getServer().getScheduler().runTaskLater(plugin, done, ticks);
                },
                () -> eventSink.onStateChanged(playerId, "スロット開始できませんでした"),
                true);
    }

    private static String formatTicketBonusLabel(SlotMath.SpinResult result) {
        if (result == null || !result.hasTicketBonus()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (GachaTicketItems.Rarity rarity : result.ticketBonuses()) {
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(GachaJaNames.ticketRarity(rarity)).append('×').append(SlotMath.TICKET_PAYOUT);
        }
        return sb.toString();
    }

    public boolean guiEnabled() {
        return plugin.getConfig().getBoolean("slot-gui-enabled", true);
    }

    public void odds(Player player) {
        player.sendMessage("§6=== スロット配当 ===");
        for (String line : SlotMath.oddsLines()) {
            player.sendMessage(line);
        }
        if (SlotLuck.current().active()) {
            player.sendMessage("§c--- テスト運 ---");
            for (String line : SlotLuck.current().statusLines()) {
                player.sendMessage(line);
            }
        }
    }

    public int scale() {
        return scale;
    }

    public long minStakeMinor() {
        return Math.max(1L, plugin.getConfig().getLong("slot-min-stake-minor", 10_000L));
    }

    public long defaultStakeMinor() {
        long min = minStakeMinor();
        return clampDefaultStake(plugin.getConfig().getLong("slot-default-stake-minor", min), min);
    }

    static long clampDefaultStake(long configuredDefault, long minMinor) {
        return Math.max(Math.max(1L, minMinor), configuredDefault);
    }

    static String validateStake(long stakeMinor, long minMinor, long maxMinor, int scale) {
        if (stakeMinor <= 0L) {
            return "金額が不正です";
        }
        if (stakeMinor < minMinor) {
            return "最低賭け金は " + BlackjackMath.formatMinor(minMinor, scale) + " コインです";
        }
        if (stakeMinor > maxMinor) {
            return "上限超過 最大=" + BlackjackMath.formatMinor(maxMinor, scale);
        }
        return null;
    }

    public boolean isSpinning(java.util.UUID playerId) {
        return isSpinInFlight(playerId);
    }

    /** True while a spin is in flight for this player (registered pending or SPIN lock held). */
    public boolean isSpinInFlight(java.util.UUID playerId) {
        return playerId != null
                && (pendingByPlayer.containsKey(playerId)
                        || "SPIN".equals(playerLocks.get(playerId)));
    }

    boolean tryAcquireLock(UUID playerId, String kind) {
        return playerId != null && kind != null && playerLocks.putIfAbsent(playerId, kind) == null;
    }

    void releaseLock(UUID playerId, String kind) {
        if (playerId != null && kind != null) {
            playerLocks.remove(playerId, kind);
        }
    }

    /**
     * Single terminal path for a registered spin: removes the pending entry and releases the
     * SPIN lock together, so no completion/failure path can leak the lock (Gate 3 P0: every
     * {@code pendingByPlayer.remove(...)} site forgot {@code releaseLock}). The lock is only
     * released when this exact pending was still registered, so a stale duplicate completion
     * cannot free a later spin's lock. Returns true when the pending was removed. This never
     * settles ledger rows; callers freeze/update durable rows before finishing.
     */
    boolean finishPending(PendingSpin pending) {
        if (pending == null || pending.playerId == null) {
            return false;
        }
        boolean removed = pendingByPlayer.remove(pending.playerId, pending);
        if (removed) {
            releaseLock(pending.playerId, "SPIN");
        }
        return removed;
    }

    /**
     * Registers a pending spin without overwriting an existing one. Returns the conflicting
     * pending already registered for the player, or null when {@code pending} was registered.
     */
    PendingSpin registerPending(PendingSpin pending) {
        return pendingByPlayer.putIfAbsent(pending.playerId, pending);
    }

    public void start() {
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            for (Player online : Bukkit.getOnlinePlayers()) {
                                recoverOrphanHolds(online);
                            }
                        },
                        40L);
    }

    public void shutdown() {
        // B-248: ledger spins are never settled here. Pending spins stay durable for startup
        // recovery (3a); shutdown only confirms/records their ledger state.
        for (UUID playerId : List.copyOf(pendingByPlayer.keySet())) {
            PendingSpin pending = pendingByPlayer.get(playerId);
            String state = pending == null ? "?" : pending.spinId;
            if (ledgerBacked() && pending != null) {
                try {
                    state =
                            ledger.getSlotSpin(pending.spinId)
                                    .map(GachaLedgerDb.SlotSpinRow::state)
                                    .orElse("MISSING");
                } catch (RuntimeException ignored) {
                    state = "UNREADABLE";
                }
            }
            plugin.getLogger()
                    .info(
                            "slot shutdown state-check (no settle) player="
                                    + playerId
                                    + " spin="
                                    + state);
        }
        for (CompletableFuture<Void> jpF : List.copyOf(inFlightJackpots)) {
            try {
                jpF.get(3L, TimeUnit.SECONDS);
            } catch (Exception ex) {
                plugin.getLogger().log(Level.WARNING, "slot shutdown await jackpot failed", ex);
            }
        }
        // In-memory cleanup only: ledger rows are NOT settled here and stay durable for startup
        // recovery (3a). Clearing both maps also drops lock-only entries (hold still in flight,
        // no pending registered yet) so no stale SPIN lock can survive on a reused instance.
        pendingByPlayer.clear();
        playerLocks.clear();
    }

    @FunctionalInterface
    public interface SpinShow {
        /** Placeholder animation only (B-248 inversion): must not settle or celebrate finale FX. */
        void show(Player player, SlotMath.SpinResult result, Runnable onComplete);

        /**
         * Settled-only presentation (legs 4a+4b confirmed, current generation, live same screen).
         * Default: no-op for legacy shows.
         */
        default void onSettled(Player player, SlotMath.SpinResult result) {}
    }

    public void spin(Player player, String amountText) {
        if (!enabled()) {
            player.sendMessage("スロットは無効です");
            return;
        }
        final long stakeMinor;
        try {
            stakeMinor = BlackjackMath.majorToMinor(amountText, scale);
        } catch (RuntimeException ex) {
            player.sendMessage("金額が不正: " + amountText);
            return;
        }
        spinWithShow(
                player,
                stakeMinor,
                (p, result, done) -> {
                    if (guiEnabled()) {
                        reelGui.open(p, result, done);
                    } else {
                        done.run();
                    }
                },
                () -> {},
                false);
    }

    public void spinWithShow(
            Player player, long stakeMinor, SpinShow show, Runnable onFail, boolean skipSettleFx) {
        if (!enabled()) {
            player.sendMessage("スロットは無効です");
            onFail.run();
            return;
        }
        UUID playerId = player.getUniqueId();
        if (pendingByPlayer.containsKey(playerId) || !tryAcquireLock(playerId, "SPIN")) {
            player.sendMessage("スピンまたは復旧処理中です — 完了を待ってください");
            onFail.run();
            return;
        }
        boolean handedOff = false;
        CasinoWagerGate.Attempt wager = null;
        try {
            long min = minStakeMinor();
            long max = plugin.getConfig().getLong("slot-max-stake-minor", 1_000_000L);
            String stakeError = validateStake(stakeMinor, min, max, scale);
            if (stakeError != null) {
                player.sendMessage(stakeError);
                onFail.run();
                return;
            }
            ActiveEconomy eco = economy();
            if (eco == null) {
                player.sendMessage("FuguCore が利用できません / 経済が有効ではありません");
                onFail.run();
                return;
            }
            if (!ledgerBacked()) {
                player.sendMessage("§c台帳が利用できません（運営確認中）");
                onFail.run();
                return;
            }
            handedOff =
                    spinLedgerBacked(player, eco, stakeMinor, min, show, onFail, skipSettleFx);
            return;
        } catch (RuntimeException ex) {
            if (wager != null) {
                dailyWagers.refund(wager);
            }
            plugin.getLogger().log(Level.WARNING, "slot spin failed player=" + playerId, ex);
            player.sendMessage("スロット開始失敗（処理エラー）");
            onFail.run();
        } finally {
            if (!handedOff) {
                releaseLock(playerId, "SPIN");
            }
        }
    }

    // ---- B-248 inverted settlement: PRE_HOLD -> SPINNING_HELD freeze -> legs 2-5 fire at once ----

    private boolean spinLedgerBacked(
            Player player,
            ActiveEconomy eco,
            long stakeMinor,
            long minStake,
            SpinShow show,
            Runnable onFail,
            boolean skipSettleFx) {
        UUID playerId = player.getUniqueId();
        String spinId = UUID.randomUUID().toString();
        String reservationId = "slot-wager:" + spinId;
        String holdIdemKey = "slot-hold:" + spinId;
        long now = System.currentTimeMillis();
        long bootGen = ledger.currentBootGeneration();
        GachaLedgerDb.SlotSpinRow spin =
                new GachaLedgerDb.SlotSpinRow(
                        spinId, holdIdemKey, null, bootGen, playerId.toString(),
                        currencyId.value(), stakeMinor, eco.ctx.controlEpoch(),
                        CasinoDay.dayKey(java.time.Instant.now()), 0L, reservationId,
                        SlotLuck.current().active(), minStake,
                        ledger.getMissStreak(playerId, GachaDropPitySource.SLOT), "NOT_STARTED", false, 0L,
                        null, null, null, "NOT_STARTED", false, 0L, null, null, "NOT_STARTED",
                        false, null, false, 0, SlotSettlementPolicy.JACKPOT_MIN_CLAIM_MINOR,
                        null, null, null, "NOT_STARTED", false, "[]", null, 0, "PRE_HOLD", now, now);
        CasinoWagerGate.Attempt wager;
        try {
            wager = dailyWagers.beginSlotPreHold(playerId, stakeMinor, spin);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "slot PRE_HOLD insert failed player=" + playerId, ex);
            player.sendMessage("スロット開始失敗（台帳エラー）");
            onFail.run();
            return false;
        }
        if (!wager.accepted()) {
            player.sendMessage(wager.message());
            onFail.run();
            return false;
        }
        final CasinoWagerGate.Attempt reservedWager = wager;
        if (!generationValid(bootGen)) {
            plugin.getLogger().warning("slot leg1 aborted (generation) spin=" + spinId);
            return false;
        }
        // Leg 1 external call marker: hold_state STARTED before holdFundsAsync (CAS-checked).
        if (!ledger.casSlotColumn(spinId, "hold_state", "NOT_STARTED", "STARTED")) {
            plugin.getLogger().severe("slot leg1 STARTED CAS failed spin=" + spinId);
            return false;
        }
        player.sendMessage(
                "スロット 仮押さえ中… 賭け金=" + BlackjackMath.formatMinor(stakeMinor, scale));
        eco.currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(holdIdemKey),
                                new PlayerId(playerId.toString()),
                                new PlayerId(treasury.toString()),
                                Money.ofMinor(currencyId, stakeMinor),
                                eco.ctx,
                                HOLD_REASON,
                                Optional.empty()))
                .whenComplete(
                        (holdRes, holdErr) -> {
                            boolean scheduled =
                                    runOnMain(
                                            () ->
                                                    afterHoldLedger(
                                                            player, eco, stakeMinor, holdRes, holdErr,
                                                            show, onFail, skipSettleFx, spinId,
                                                            reservedWager));
                            if (!scheduled) {
                                // No quiet hold release (abolished): row stays PRE_HOLD/STARTED for
                                // startup recovery to freeze as PRE_HOLD_UNKNOWN_FROZEN. The
                                // in-memory SPIN lock, however, must be freed here or the player
                                // is rejected forever (Gate 3 P0).
                                plugin.getLogger()
                                        .severe(
                                                "slot hold result could not be delivered to main thread spin="
                                                        + spinId);
                                releaseLock(playerId, "SPIN");
                            }
                        });
        return true;
    }

    private GachaLedgerDb.SlotSpinRow freezeRow(
            GachaLedgerDb.SlotSpinRow base, java.util.function.Consumer<SlotRowBuilder> mut) {
        SlotRowBuilder b = new SlotRowBuilder(base);
        mut.accept(b);
        return b.build();
    }

    private static final class SlotRowBuilder {
        private String holdOpId;
        private String holdState;
        private boolean coinWin;
        private long profitMinor;
        private String holdSettlementKind;
        private String holdSettleIdemKey;
        private String holdSettleOpId;
        private String holdSettleState;
        private boolean winRequired;
        private long winMinor;
        private String winIdem;
        private String winOp;
        private String winState;
        private boolean statsRecorded;
        private String snapshot;
        private boolean jpRequired;
        private int jpBps;
        private Long jpMinor;
        private String jpIdem;
        private String jpOp;
        private String jpState;
        private boolean ticketEligible;
        private String naturalJson;
        private String pityRarity;
        private int ticketCount;
        private String state;
        private final GachaLedgerDb.SlotSpinRow base;

        SlotRowBuilder(GachaLedgerDb.SlotSpinRow base) {
            this.base = base;
            this.holdOpId = base.holdOpId();
            this.holdState = base.holdState();
            this.coinWin = base.coinWin();
            this.profitMinor = base.profitMinor();
            this.holdSettlementKind = base.holdSettlementKind();
            this.holdSettleIdemKey = base.holdSettleIdemKey();
            this.holdSettleOpId = base.holdSettleOpId();
            this.holdSettleState = base.holdSettleState();
            this.winRequired = base.winTransferRequired();
            this.winMinor = base.winTransferMinor();
            this.winIdem = base.winTransferIdemKey();
            this.winOp = base.winTransferOpId();
            this.winState = base.winTransferState();
            this.statsRecorded = base.statsRecorded();
            this.snapshot = base.roundStatsSnapshot();
            this.jpRequired = base.jackpotRequired();
            this.jpBps = base.jackpotSliceBps();
            this.jpMinor = base.jackpotMinor();
            this.jpIdem = base.jackpotIdemKey();
            this.jpOp = base.jackpotOpId();
            this.jpState = base.jackpotState();
            this.ticketEligible = base.ticketEligible();
            this.naturalJson = base.naturalTicketsJson();
            this.pityRarity = base.pityEvaluatedTicketRarity();
            this.ticketCount = base.ticketCountToGrant();
            this.state = base.state();
        }

        GachaLedgerDb.SlotSpinRow build() {
            return new GachaLedgerDb.SlotSpinRow(
                    base.spinId(), base.holdIdemKey(), holdOpId, base.bootGeneration(),
                    base.playerUuid(), base.currencyId(), base.stakeMinor(), base.controlEpoch(),
                    base.businessDayKey(), base.configGeneration(), base.wagerReservationId(),
                    base.slotLuckActive(), base.minStakeMinor(), base.streakAtStart(), holdState,
                    coinWin, profitMinor, holdSettlementKind, holdSettleIdemKey, holdSettleOpId,
                    holdSettleState, winRequired, winMinor, winIdem, winOp, winState,
                    statsRecorded, snapshot, jpRequired, jpBps, base.jackpotMinClaimMinor(),
                    jpMinor, jpIdem, jpOp, jpState, ticketEligible, naturalJson, pityRarity,
                    ticketCount, state, base.createdMs(), System.currentTimeMillis());
        }
    }

    private void afterHoldLedger(
            Player player,
            ActiveEconomy eco,
            long stakeMinor,
            CurrencyService.PostingResult hold,
            Throwable err,
            SpinShow show,
            Runnable onFail,
            boolean skipSettleFx,
            String spinId,
            CasinoWagerGate.Attempt wager) {
        try {
            afterHoldLedgerInternal(
                    player, eco, stakeMinor, hold, err, show, onFail, skipSettleFx, spinId, wager);
        } catch (RuntimeException ex) {
            // Safety net for any exception path (ledger TX, CAS, roll, leg dispatch): the lock
            // was acquired in spinWithShow and handed off, so it must be freed on every outcome.
            // Ledger rows stay durable in whatever frozen/STARTED state they reached; startup
            // recovery (3a) remains the only settler of such residues.
            plugin.getLogger().log(Level.SEVERE, "slot afterHold failed spin=" + spinId, ex);
            PendingSpin stuck = player == null ? null : pendingByPlayer.get(player.getUniqueId());
            if (stuck != null && spinId != null && spinId.equals(stuck.spinId)) {
                finishPending(stuck);
            } else if (stuck == null && player != null) {
                // No pending registered for this spin yet: this spin still owns the lock.
                // (A pending for a different spin would own it instead; leave it alone.)
                releaseLock(player.getUniqueId(), "SPIN");
            }
            try {
                if (onFail != null) {
                    onFail.run();
                }
            } catch (RuntimeException ignored) {
                // Fail callback must never resurrect the lock leak.
            }
        }
    }

    private void afterHoldLedgerInternal(
            Player player,
            ActiveEconomy eco,
            long stakeMinor,
            CurrencyService.PostingResult hold,
            Throwable err,
            SpinShow show,
            Runnable onFail,
            boolean skipSettleFx,
            String spinId,
            CasinoWagerGate.Attempt wager) {
        UUID playerId = player.getUniqueId();
        GachaLedgerDb.SlotSpinRow row =
                ledger.getSlotSpin(spinId).orElse(null);
        if (row == null) {
            plugin.getLogger().severe("slot spin row missing spin=" + spinId);
            releaseLock(playerId, "SPIN");
            onFail.run();
            return;
        }
        boolean definitiveReject =
                err == null
                        && hold != null
                        && !hold.replay()
                        && hold.errorCode() != null
                        && SlotSettlementPolicy.DEFINITIVE_NOT_SENT.contains(hold.errorCode().name());
        boolean holdOk =
                err == null
                        && hold != null
                        && hold.errorCode() == FuguErrorCode.OK
                        && hold.operationId().isPresent()
                        && !hold.replay();
        if (!holdOk) {
            if (definitiveReject) {
                // Confirmed not held: cancel PRE_HOLD and release the RESERVED wager only.
                GachaLedgerDb.SlotSpinRow cancelled =
                        freezeRow(row, b -> {
                            b.state = "PRE_HOLD_CONFIRMED_CANCELLED";
                            b.holdState = "NOT_STARTED";
                        });
                ledger.updateSlotSpinRow(cancelled);
                ledger.deleteWagerHold(wager.reservationId(), "RESERVED");
            } else {
                GachaLedgerDb.SlotSpinRow frozen =
                        freezeRow(row, b -> b.state = "PRE_HOLD_UNKNOWN_FROZEN");
                ledger.updateSlotSpinRow(frozen);
                plugin.getLogger()
                        .severe("slot PRE_HOLD outcome unknown spin=" + spinId + " err=" + err);
            }
            if (player.isOnline()) {
                player.sendMessage("スロット開始失敗: 残高不足または仮押さえ失敗");
            }
            releaseLock(playerId, "SPIN");
            onFail.run();
            return;
        }
        OperationId holdOp = hold.operationId().get();
        if (!plugin.isEnabled() || !player.isOnline() || pendingByPlayer.containsKey(playerId)) {
            GachaLedgerDb.SlotSpinRow frozen =
                    freezeRow(row, b -> b.state = "PRE_HOLD_UNKNOWN_FROZEN");
            ledger.updateSlotSpinRow(frozen);
            plugin.getLogger()
                    .severe("slot hold confirmed but session cannot freeze spin=" + spinId);
            if (player.isOnline()) {
                player.sendMessage("スロット開始失敗: セッション競合");
            }
            releaseLock(playerId, "SPIN");
            onFail.run();
            return;
        }
        SlotMath.SpinResult result = SlotMath.roll(stakeMinor);
        if (SlotLuck.current().active()) {
            player.sendMessage("§c[テスト運] " + SlotLuck.current().shortLabel());
        }
        long profitMinor = SlotMath.cashPayoutMinor(result.profitMultiplier(), stakeMinor);
        long extraMinor = SlotMath.winProfitTransferMinor(result.profitMultiplier(), stakeMinor);
        boolean coinWin = result.coinWin();
        boolean eligible =
                SlotSettlementPolicy.ticketEligible(stakeMinor, row.minStakeMinor(), row.slotLuckActive());
        int jpBps = SlotSettlementPolicy.jackpotSliceBps(result.profitMultiplier());
        List<String> naturalNames = new ArrayList<>();
        for (GachaTicketItems.Rarity rarity : result.ticketBonuses()) {
            naturalNames.add(rarity.name());
        }
        String naturalJson = naturalNames.toString().replace(" ", "");
        GachaLedgerDb.SlotSpinRow frozen =
                freezeRow(
                        row,
                        b -> {
                            b.holdOpId = holdOp.value();
                            b.holdState = "HELD";
                            b.coinWin = coinWin;
                            b.profitMinor = profitMinor;
                            b.holdSettlementKind = coinWin ? "RELEASE_AND_WIN_TRANSFER" : "CAPTURE";
                            b.holdSettleIdemKey = holdSettleKey(holdOp, coinWin);
                            b.holdSettleState = "NOT_STARTED";
                            b.winRequired = extraMinor > 0L;
                            b.winMinor = extraMinor;
                            b.winIdem = "slot-win-" + playerId + "-" + holdOp.value();
                            b.winState = "NOT_STARTED";
                            b.jpRequired = jpBps > 0;
                            b.jpBps = jpBps;
                            b.jpIdem = "slot-jackpot:" + spinId;
                            b.jpState = "NOT_STARTED";
                            b.ticketEligible = eligible;
                            b.naturalJson = naturalJson;
                            b.state = "SPINNING_HELD";
                        });
        boolean frozenAndAttached =
                ledger.inTransaction(
                        conn -> {
                            boolean rowOk = ledger.updateSlotSpinRowTx(conn, frozen);
                            boolean attachOk =
                                    ledger.casWagerHoldStateTx(
                                            conn, wager.reservationId(), "RESERVED", "ATTACHED",
                                            holdOp.value());
                            if (!rowOk || !attachOk) {
                                throw new java.sql.SQLException("leg1 freeze/attach CAS failed");
                            }
                            return true;
                        });
        if (!frozenAndAttached) {
            GachaLedgerDb.SlotSpinRow bad =
                    freezeRow(frozen, b -> b.state = "HOLD_SETTLE_UNKNOWN_FROZEN");
            ledger.updateSlotSpinRow(bad);
            plugin.getLogger().severe("slot wager attach CAS failed spin=" + spinId);
            releaseLock(playerId, "SPIN");
            onFail.run();
            return;
        }
        PendingSpin pending =
                new PendingSpin(
                        playerId, stakeMinor, holdOp, result, eco, skipSettleFx, spinId,
                        wager.reservationId(), show);
        PendingSpin conflicting = registerPending(pending);
        if (conflicting != null) {
            // Another spin is already registered for this player and owns the SPIN lock: freeze
            // this row as unknown, but neither remove that pending nor release its lock.
            GachaLedgerDb.SlotSpinRow bad =
                    freezeRow(frozen, b -> b.state = "HOLD_SETTLE_UNKNOWN_FROZEN");
            ledger.updateSlotSpinRow(bad);
            plugin.getLogger()
                    .severe("slot pending registration conflict spin=" + spinId);
            onFail.run();
            return;
        }
        // 400-tick watchdog is state-confirmation only in the ledger path (never settles).
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            PendingSpin stuck = pendingByPlayer.get(playerId);
                            if (stuck == pending) {
                                plugin.getLogger()
                                        .warning(
                                                "slot watchdog state-check (no auto-settle) spin=" + spinId);
                            }
                        },
                        400L);
        // Placeholder show only; finale presentation waits for onSettled after legs 4a+4b.
        try {
            if (show != null) {
                show.show(player, result, () -> {});
            } else if (guiEnabled()) {
                reelGui.open(player, result, () -> {});
            }
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("slot placeholder show failed: " + ex.getMessage());
        }
        // Legs 2+3 fire immediately after SPINNING_HELD freeze (inverted path).
        startLedgerLegs(player, eco, pending, frozen);
    }

    private void startLedgerLegs(
            Player player, ActiveEconomy eco, PendingSpin pending, GachaLedgerDb.SlotSpinRow frozen) {
        String spinId = frozen.spinId();
        if (!generationValid(frozen.bootGeneration())) {
            plugin.getLogger().warning("slot legs aborted (generation) spin=" + spinId);
            finishPending(pending);
            return;
        }
        if (!ledger.casSlotColumn(spinId, "hold_settle_state", "NOT_STARTED", "STARTED")) {
            plugin.getLogger().severe("slot leg2 marker CAS failed spin=" + spinId);
            finishPending(pending);
            return;
        }
        String holdKey = holdSettleKey(pending.hold, pending.result.coinWin());
        CompletableFuture<CurrencyService.PostingResult> leg2 =
                pending.result.coinWin()
                        ? eco.currency.releaseHoldAsync(
                                new CurrencyService.ReleaseRequest(
                                        new IdempotencyKey(holdKey), pending.hold, eco.ctx))
                        : eco.currency.captureHoldAsync(
                                new CurrencyService.CaptureRequest(
                                        new IdempotencyKey(holdKey), pending.hold, eco.ctx));
        leg2.whenComplete(
                (res, legErr) ->
                        runOnMainFinishing(
                                pending, () -> afterLedgerLeg2(player, eco, pending, res, legErr)));
    }

    private static boolean strictLegOk(
            CurrencyService.PostingResult res, Throwable err, boolean allowReleased) {
        if (err != null || res == null || res.errorCode() != FuguErrorCode.OK || res.replay()) {
            return false;
        }
        if (res.operationId().isEmpty()) {
            return false;
        }
        String status = res.status().map(Enum::name).orElse(null);
        if (status == null) {
            return true;
        }
        return "COMMITTED".equals(status) || (allowReleased && "RELEASED".equals(status));
    }

    private void afterLedgerLeg2(
            Player player, ActiveEconomy eco, PendingSpin pending,
            CurrencyService.PostingResult res, Throwable legErr) {
        String spinId = pending.spinId;
        GachaLedgerDb.SlotSpinRow row = ledger.getSlotSpin(spinId).orElse(null);
        if (row == null) {
            finishPending(pending);
            return;
        }
        if (!strictLegOk(res, legErr, pending.result.coinWin())) {
            GachaLedgerDb.SlotSpinRow bad =
                    freezeRow(row, b -> b.state = "HOLD_SETTLE_UNKNOWN_FROZEN");
            ledger.updateSlotSpinRow(bad);
            finishPending(pending);
            plugin.getLogger().severe("slot leg2 failed spin=" + spinId + " err=" + legErr);
            if (player != null && player.isOnline()) {
                player.sendMessage("§cスロット精算エラー。運営確認中です（自動返金は行いません）");
            }
            return;
        }
        if (!generationValid(row.bootGeneration())) {
            plugin.getLogger().warning("slot leg3 aborted (generation) spin=" + spinId);
            finishPending(pending);
            return;
        }
        String settleOp =
                res.operationId().map(dev.fugu.contracts.ids.OperationId::value).orElse(null);
        if (row.winTransferRequired()) {
            GachaLedgerDb.SlotSpinRow mid =
                    freezeRow(
                            row,
                            b -> {
                                b.state = "HOLD_SETTLED_PENDING_WIN";
                                b.holdSettleState = "COMMITTED";
                                b.holdSettleOpId = settleOp;
                            });
            ledger.updateSlotSpinRow(mid);
            if (!generationValid(mid.bootGeneration())) {
                plugin.getLogger().warning("slot leg3 aborted (generation) spin=" + spinId);
                finishPending(pending);
                return;
            }
            if (!ledger.casSlotColumn(spinId, "win_transfer_state", "NOT_STARTED", "STARTED")) {
                GachaLedgerDb.SlotSpinRow cur = ledger.getSlotSpin(spinId).orElse(mid);
                GachaLedgerDb.SlotSpinRow bad =
                        freezeRow(cur, b -> b.state = "WIN_TRANSFER_FAILED_FROZEN");
                ledger.updateSlotSpinRow(bad);
                finishPending(pending);
                plugin.getLogger().severe("slot leg3 marker CAS failed spin=" + spinId);
                return;
            }
            String winIdem =
                    mid.winTransferIdemKey() == null
                            ? "slot-win-" + pending.playerId + "-" + pending.hold.value()
                            : mid.winTransferIdemKey();
            long extraMinor = mid.winTransferMinor();
            CompletableFuture<CurrencyService.PostingResult> leg3;
            try {
                leg3 =
                        eco.currency.transferAsync(
                                new CurrencyService.TransferRequest(
                                        new IdempotencyKey(winIdem),
                                        new PlayerId(treasury.toString()),
                                        new PlayerId(pending.playerId.toString()),
                                        Money.ofMinor(currencyId, extraMinor),
                                        eco.ctx,
                                        "slot_win"));
            } catch (RuntimeException ex) {
                GachaLedgerDb.SlotSpinRow cur = ledger.getSlotSpin(spinId).orElse(mid);
                GachaLedgerDb.SlotSpinRow bad =
                        freezeRow(cur, b -> b.state = "WIN_TRANSFER_FAILED_FROZEN");
                ledger.updateSlotSpinRow(bad);
                finishPending(pending);
                plugin.getLogger().log(Level.SEVERE, "slot leg3 dispatch failed spin=" + spinId, ex);
                return;
            }
            leg3.whenComplete(
                    (res3, err3) ->
                            runOnMainFinishing(
                                    pending,
                                    () -> afterLedgerLeg3(player, eco, pending, res3, err3)));
            return;
        }
        GachaLedgerDb.SlotSpinRow settled =
                freezeRow(
                        row,
                        b -> {
                            b.state = "CORE_SETTLED_PENDING_LEDGER";
                            b.holdSettleState = "COMMITTED";
                            b.holdSettleOpId = settleOp;
                        });
        ledger.updateSlotSpinRow(settled);
        proceedLedgerLeg4(player, eco, pending, settled);
    }

    private void afterLedgerLeg3(
            Player player, ActiveEconomy eco, PendingSpin pending,
            CurrencyService.PostingResult res, Throwable legErr) {
        String spinId = pending.spinId;
        GachaLedgerDb.SlotSpinRow row = ledger.getSlotSpin(spinId).orElse(null);
        if (row == null) {
            finishPending(pending);
            return;
        }
        if (!strictLegOk(res, legErr, false)) {
            GachaLedgerDb.SlotSpinRow bad =
                    freezeRow(row, b -> b.state = "WIN_TRANSFER_FAILED_FROZEN");
            ledger.updateSlotSpinRow(bad);
            finishPending(pending);
            plugin.getLogger().severe("slot leg3 failed spin=" + spinId + " err=" + legErr);
            if (player != null && player.isOnline()) {
                player.sendMessage("§cスロット精算エラー。運営確認中です（自動返金は行いません）");
            }
            return;
        }
        if (!generationValid(row.bootGeneration())) {
            plugin.getLogger().warning("slot leg4 aborted (generation) spin=" + spinId);
            finishPending(pending);
            return;
        }
        String winOp = res.operationId().map(dev.fugu.contracts.ids.OperationId::value).orElse(null);
        GachaLedgerDb.SlotSpinRow settled =
                freezeRow(
                        row,
                        b -> {
                            b.state = "CORE_SETTLED_PENDING_LEDGER";
                            b.winState = "COMMITTED";
                            b.winOp = winOp;
                        });
        ledger.updateSlotSpinRow(settled);
        proceedLedgerLeg4(player, eco, pending, settled);
    }

    private void proceedLedgerLeg4(
            Player player, ActiveEconomy eco, PendingSpin pending,
            GachaLedgerDb.SlotSpinRow afterLeg3) {
        String spinId = pending.spinId;
        List<String> natural = new ArrayList<>();
        for (GachaTicketItems.Rarity rarity : pending.result.ticketBonuses()) {
            natural.add(rarity.name());
        }
        boolean minEligible = pending.stakeMinor >= afterLeg3.minStakeMinor();
        long payout = pending.result.coinWin() ? afterLeg3.profitMinor() : 0L;
        long poolContrib =
                statsStore == null
                        ? 0L
                        : statsStore.expectedPoolContribMinor(pending.stakeMinor, payout, false);
        RoundStatsSnapshot snapshot =
                new RoundStatsSnapshot(
                        pending.playerId.toString(), pending.stakeMinor, payout, false, poolContrib);
        GachaLedgerDb.DropPityEvaluation[] evalBox = new GachaLedgerDb.DropPityEvaluation[1];
        List<String> deliveryIds = new ArrayList<>();
        GachaLedgerDb.SlotSpinRow[] leg4aBox = new GachaLedgerDb.SlotSpinRow[1];
        boolean committed;
        try {
            committed =
                    ledger.inTransaction(
                            conn -> {
                                if (!ledger.commitWagerHoldTx(conn, pending.hold.value())) {
                                    throw new java.sql.SQLException("leg4a wager commit failed");
                                }
                                GachaLedgerDb.DropPityEvaluation eval =
                                        dropPityService == null
                                                ? new GachaLedgerDb.DropPityEvaluation(
                                                        false, false, 0, 0, List.of(), "UNAVAILABLE_OFF")
                                                : dropPityService.evaluateSlotTx(
                                                        conn, pending.playerId, spinId, minEligible,
                                                        afterLeg3.slotLuckActive(), natural,
                                                        pending.stakeMinor, afterLeg3.streakAtStart());
                                evalBox[0] = eval;
                                List<String> granted =
                                        eval.grantedRarities() == null
                                                ? List.of()
                                                : eval.grantedRarities();
                                int ticketCount = granted.size() * SlotMath.TICKET_PAYOUT
                                        ;
                                String pityRarity =
                                        eval.pityTriggered() && !granted.isEmpty()
                                                ? granted.get(0)
                                                : null;
                                long now = System.currentTimeMillis();
                                int index = 0;
                                for (String raw : granted) {
                                    index++;
                                    GachaTicketItems.Rarity rarity =
                                            GachaTicketItems.Rarity.parse(raw).orElse(null);
                                    if (rarity == null) {
                                        continue;
                                    }
                                    ItemStack ticketStack =
                                            GachaTicketItems.create(rarity, SlotMath.TICKET_PAYOUT);
                                    byte[] bytes;
                                    try {
                                        bytes = ticketStack.serializeAsBytes();
                                    } catch (RuntimeException ex) {
                                        throw new java.sql.SQLException("slot ticket bytes failed", ex);
                                    }
                                    String deliveryId = java.util.UUID.randomUUID().toString();
                                    deliveryIds.add(deliveryId);
                                    GachaLedgerDb.insertDeliveryLocked(
                                            conn,
                                            new GachaLedgerDb.DeliveryEntitlementRow(
                                                    deliveryId, spinId + ":" + index, spinId, null,
                                                    pending.playerId.toString(),
                                                    "SLOT", spinId, false,
                                                    SlotMath.TICKET_PAYOUT, 0, SlotMath.TICKET_PAYOUT,
                                                    0, 0, null, 0L, null, null, null, null, null,
                                                    null, null, bytes, "PENDING_DELIVERY", "",
                                                    now, now));
                                }
                                GachaLedgerDb.SlotSpinRow leg4a =
                                        freezeRow(
                                                afterLeg3,
                                                b -> {
                                                    b.snapshot = snapshot.toCanonicalJson();
                                                    b.ticketCount = ticketCount;
                                                    b.pityRarity = pityRarity;
                                                    b.state = "SETTLED_TICKET_EVALUATED";
                                                });
                                leg4aBox[0] = leg4a;
                                if (!ledger.updateSlotSpinRowTx(conn, leg4a)) {
                                    throw new java.sql.SQLException("leg4a row CAS failed");
                                }
                                return true;
                            });
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "slot leg4a TX failed spin=" + spinId, ex);
            committed = false;
        }
        if (!committed) {
            GachaLedgerDb.SlotSpinRow cur =
                    ledger.getSlotSpin(spinId).orElse(afterLeg3);
            GachaLedgerDb.SlotSpinRow bad =
                    freezeRow(cur, b -> b.state = "SETTLE_UNKNOWN_FROZEN");
            ledger.updateSlotSpinRow(bad);
            finishPending(pending);
            plugin.getLogger().severe("slot leg4a TX failed spin=" + spinId);
            return;
        }
        GachaLedgerDb.SlotSpinRow leg4a = leg4aBox[0];
        // Leg 4b: idempotent casino.db round record; settled-confirmation only on full match.
        CasinoStatsStore.RoundRecordResult rr =
                statsStore == null
                        ? CasinoStatsStore.RoundRecordResult.CONFLICT_FROZEN
                        : statsStore.recordRoundBySpinId(spinId, snapshot);
        if (rr == CasinoStatsStore.RoundRecordResult.CONFLICT_FROZEN) {
            GachaLedgerDb.SlotSpinRow cur = ledger.getSlotSpin(spinId).orElse(leg4a);
            GachaLedgerDb.SlotSpinRow bad =
                    freezeRow(cur, b -> b.state = "SLOT_STATE_CONFLICT_FROZEN");
            ledger.updateSlotSpinRow(bad);
            finishPending(pending);
            plugin.getLogger().severe("slot leg4b stats conflict spin=" + spinId);
            return;
        }
        GachaLedgerDb.SlotSpinRow recorded =
                freezeRow(leg4a, b -> b.statsRecorded = true);
        ledger.updateSlotSpinRow(recorded);
        // Inventory delivery happens only after 4a (ticket freeze) AND 4b (stats) are durable.
        if (pullService != null && player != null && player.isOnline()) {
            for (String deliveryId : deliveryIds) {
                pullService.dispatchPendingDelivery(player, deliveryId);
            }
        }
        // Leg 5 (after stats_recorded=1).
        startLedgerJackpotLeg(player, eco, pending, recorded, snapshot);
    }

    private void startLedgerJackpotLeg(
            Player player,
            ActiveEconomy eco,
            PendingSpin pending,
            GachaLedgerDb.SlotSpinRow row,
            RoundStatsSnapshot snapshot) {
        if (!row.jackpotRequired()) {
            presentLedgerSettled(player, pending, row, 0L);
            return;
        }
        // STARTED is persisted (CAS-checked) BEFORE the pool claim and the transfer.
        if (!ledger.casSlotColumn(pending.spinId, "jackpot_state", "NOT_STARTED", "STARTED")) {
            plugin.getLogger().severe("slot jackpot STARTED CAS failed spin=" + pending.spinId);
            presentLedgerSettled(player, pending, row, 0L);
            return;
        }
        if (!generationValid(row.bootGeneration())) {
            GachaLedgerDb.SlotSpinRow cur = ledger.getSlotSpin(pending.spinId).orElse(row);
            GachaLedgerDb.SlotSpinRow frozen =
                    freezeRow(cur, b -> b.jpState = "JACKPOT_UNKNOWN_FROZEN");
            ledger.updateSlotSpinRow(frozen);
            presentLedgerSettled(player, pending, frozen, 0L);
            return;
        }
        CasinoStatsStore.JackpotClaimResult claim =
                statsStore == null
                        ? new CasinoStatsStore.JackpotClaimResult(
                                CasinoStatsStore.JackpotClaimResult.CONFLICT, 0L)
                        : statsStore.claimJackpotBySpinId(
                                pending.spinId, pending.playerId, row.jackpotSliceBps(),
                                row.jackpotMinClaimMinor());
        if (CasinoStatsStore.JackpotClaimResult.SKIPPED_BELOW_MIN.equals(claim.state())) {
            GachaLedgerDb.SlotSpinRow cur = ledger.getSlotSpin(pending.spinId).orElse(row);
            GachaLedgerDb.SlotSpinRow done =
                    freezeRow(
                            cur,
                            b -> {
                                b.jpState = "SKIPPED_BELOW_MIN";
                                b.jpMinor = 0L;
                            });
            ledger.updateSlotSpinRow(done);
            presentLedgerSettled(player, pending, done, 0L);
            return;
        }
        if (!CasinoStatsStore.JackpotClaimResult.CLAIMED.equals(claim.state())) {
            GachaLedgerDb.SlotSpinRow cur = ledger.getSlotSpin(pending.spinId).orElse(row);
            GachaLedgerDb.SlotSpinRow frozen =
                    freezeRow(cur, b -> b.jpState = "JACKPOT_UNKNOWN_FROZEN");
            ledger.updateSlotSpinRow(frozen);
            plugin.getLogger().severe("slot jackpot claim conflict spin=" + pending.spinId);
            presentLedgerSettled(player, pending, frozen, 0L);
            return;
        }
        long jpMinor = claim.claimMinor();
        String jpIdem = row.jackpotIdemKey() == null
                ? "slot-jackpot:" + pending.spinId
                : row.jackpotIdemKey();
        GachaLedgerDb.SlotSpinRow claimed =
                freezeRow(
                        ledger.getSlotSpin(pending.spinId).orElse(row),
                        b -> {
                            b.jpMinor = jpMinor;
                            b.jpIdem = jpIdem;
                        });
        ledger.updateSlotSpinRow(claimed);
        if (!generationValid(claimed.bootGeneration())) {
            GachaLedgerDb.SlotSpinRow cur = ledger.getSlotSpin(pending.spinId).orElse(claimed);
            GachaLedgerDb.SlotSpinRow frozen =
                    freezeRow(cur, b -> b.jpState = "JACKPOT_UNKNOWN_FROZEN");
            ledger.updateSlotSpinRow(frozen);
            presentLedgerSettled(player, pending, frozen, 0L);
            return;
        }
        CompletableFuture<CurrencyService.PostingResult> transfer;
        try {
            transfer =
                    eco.currency.transferAsync(
                            new CurrencyService.TransferRequest(
                                    new IdempotencyKey(jpIdem),
                                    new PlayerId(treasury.toString()),
                                    new PlayerId(pending.playerId.toString()),
                                    Money.ofMinor(currencyId, jpMinor),
                                    eco.ctx,
                                    "slot_jackpot"));
        } catch (RuntimeException ex) {
            freezeJackpotUnknown(pending, jpMinor);
            presentLedgerSettled(player, pending, claimed, 0L);
            return;
        }
        transfer.whenComplete(
                (res, jpErr) -> {
                    SlotSettlementPolicy.JackpotTransferClass cls;
                    try {
                        cls =
                                SlotSettlementPolicy.classifyJackpotTransfer(
                                        jpErr != null,
                                        res == null || res.errorCode() == null
                                                ? ""
                                                : res.errorCode().name(),
                                        res != null && res.replay(),
                                        res == null
                                                ? null
                                                : res.status().map(Enum::name).orElse(null),
                                        res != null && res.operationId().isPresent());
                    } catch (RuntimeException ex) {
                        plugin.getLogger()
                                .log(Level.SEVERE, "slot jackpot classification failed spin=" + pending.spinId, ex);
                        finishPending(pending);
                        return;
                    }
                    runOnMainFinishing(
                            pending,
                            () -> {
                                GachaLedgerDb.SlotSpinRow cur =
                                        ledger.getSlotSpin(pending.spinId).orElse(claimed);
                                if (cls == SlotSettlementPolicy.JackpotTransferClass.COMMITTED) {
                                    String opId =
                                            res.operationId()
                                                    .map(OperationId::value)
                                                    .orElse(null);
                                    // Design 5.4 persistence order: casino.db jackpot_claims ->
                                    // TRANSFERRED (+ recordBestPayout) is durable FIRST; only then
                                    // slot_spins.jackpot_state = COMMITTED. A casino.db failure must
                                    // never advance the ledger row to COMMITTED.
                                    GachaLedgerDb.SlotSpinRow[] doneBox = {cur};
                                    boolean casinoCommitted =
                                            commitJackpotToCasinoFirst(
                                                    statsStore,
                                                    pending.spinId,
                                                    opId,
                                                    pending.playerId,
                                                    pending.result.coinWin()
                                                            ? SlotMath.cashPayoutMinor(
                                                                            pending.result
                                                                                    .profitMultiplier(),
                                                                            pending.stakeMinor)
                                                                    + jpMinor
                                                            : jpMinor,
                                                    () -> {
                                                        GachaLedgerDb.SlotSpinRow done =
                                                                freezeRow(
                                                                        cur,
                                                                        b -> {
                                                                            b.jpState = "COMMITTED";
                                                                            b.jpOp = opId;
                                                                        });
                                                        ledger.updateSlotSpinRow(done);
                                                        doneBox[0] = done;
                                                    });
                                    if (!casinoCommitted) {
                                        GachaLedgerDb.SlotSpinRow frozen =
                                                freezeRow(
                                                        cur,
                                                        b -> {
                                                            b.jpState = "JACKPOT_UNKNOWN_FROZEN";
                                                            b.jpOp = opId;
                                                        });
                                        ledger.updateSlotSpinRow(frozen);
                                        plugin.getLogger()
                                                .severe(
                                                        "slot jackpot casino.db TRANSFERRED failed (ledger not COMMITTED) spin="
                                                                + pending.spinId);
                                        presentLedgerSettled(player, pending, frozen, 0L);
                                    } else {
                                        presentLedgerSettled(player, pending, doneBox[0], jpMinor);
                                    }
                                } else if (cls
                                                == SlotSettlementPolicy
                                                        .JackpotTransferClass
                                                        .DEFINITELY_NOT_SENT_REFUNDABLE
                                        && generationValid(cur.bootGeneration())) {
                                    boolean refunded =
                                            statsStore != null
                                                    && statsStore.refundJackpotClaimBySpinId(pending.spinId);
                                    if (refunded) {
                                        GachaLedgerDb.SlotSpinRow done =
                                                freezeRow(cur, b -> b.jpState = "REFUNDED");
                                        ledger.updateSlotSpinRow(done);
                                        presentLedgerSettled(player, pending, done, 0L);
                                    } else {
                                        freezeJackpotUnknown(pending, jpMinor);
                                        presentLedgerSettled(player, pending, cur, 0L);
                                    }
                                } else {
                                    // Unknown/replay/exception/stale generation: refund forbidden.
                                    GachaLedgerDb.SlotSpinRow frozen =
                                            freezeRow(cur, b -> b.jpState = "JACKPOT_UNKNOWN_FROZEN");
                                    ledger.updateSlotSpinRow(frozen);
                                    plugin.getLogger()
                                            .severe(
                                                    "slot jackpot transfer unknown (no refund) spin="
                                                            + pending.spinId);
                                    presentLedgerSettled(player, pending, frozen, 0L);
                                }
                            });
                });
    }

    /**
     * Leg-5 casino-first commit (design 5.4): {@code jackpot_claims -&gt; TRANSFERRED} plus
     * {@code recordBestPayout} in casino.db are durable before {@code afterCasino} runs (the
     * ledger {@code COMMITTED} update). Returns {@code false} without running {@code afterCasino}
     * when casino.db is unavailable or the claim is not in a transferable state.
     */
    static boolean commitJackpotToCasinoFirst(
            CasinoStatsStore statsStore,
            String spinId,
            String opId,
            UUID playerId,
            long bestPayoutMinor,
            Runnable afterCasino) {
        if (statsStore == null) {
            return false;
        }
        if (!statsStore.markJackpotClaimTransferred(spinId, opId == null ? "" : opId)) {
            return false;
        }
        statsStore.recordBestPayout(playerId, bestPayoutMinor);
        if (afterCasino != null) {
            afterCasino.run();
        }
        return true;
    }

    private void freezeJackpotUnknown(PendingSpin pending, long jpMinor) {
        GachaLedgerDb.SlotSpinRow cur = ledger.getSlotSpin(pending.spinId).orElse(null);
        if (cur != null) {
            GachaLedgerDb.SlotSpinRow frozen =
                    freezeRow(
                            cur,
                            b -> {
                                b.jpState = "JACKPOT_UNKNOWN_FROZEN";
                                b.jpMinor = jpMinor;
                            });
            ledger.updateSlotSpinRow(frozen);
        }
    }

    /**
     * B-285: typed read of the slot-announce destination. A non-String config value (for
     * example an unquoted number) yields INVALID — never a silent fall back to the legacy
     * DiscordSRV channel — because {@code getString(key, "")} would mask it as empty.
     */
    static DiscordSrvRelay.AnnounceConfig announceConfigOf(ConfigurationSection config) {
        return DiscordSrvRelay.readAnnounceConfig(config);
    }

    /** B-289: typed read of the minimum coin multiplier for public slot shouts. */
    static long announceMinMultOf(ConfigurationSection config) {
        return SlotAnnounce.readMinMult(config);
    }

    /**
     * B-289: immutable pair read once per settlement from a single config reference, so the
     * Discord destination and the minimum multiplier always come from the same config generation.
     */
    record AnnounceSettings(DiscordSrvRelay.AnnounceConfig discord, long minMult) {}

    static AnnounceSettings announceSettingsOf(ConfigurationSection config) {
        return new AnnounceSettings(announceConfigOf(config), announceMinMultOf(config));
    }

    /** Legs 4a+4b (and leg 5) done: present only on current generation to the live same screen. */
    private void presentLedgerSettled(
            Player player, PendingSpin pending, GachaLedgerDb.SlotSpinRow row, long confirmedJp) {
        finishPending(pending);
        Player online = player != null && player.isOnline() ? player : Bukkit.getPlayer(pending.playerId);
        if (online == null || !online.isOnline() || !generationValid(row.bootGeneration())) {
            return; // restart recovery / offline: no settled presentation
        }
        SlotMath.SpinResult result = pending.result;
        long payout = result.coinWin()
                ? SlotMath.cashPayoutMinor(result.profitMultiplier(), pending.stakeMinor)
                : 0L;
        AnnounceSettings announceSettings = announceSettingsOf(plugin.getConfig());
        SlotAnnounce.afterSettle(
                plugin,
                online.getName(),
                result,
                pending.stakeMinor,
                payout,
                scale,
                announceSettings.discord(),
                announceSettings.minMult());
        SlotMath.Symbol[] r = result.reels();
        companionViews.put(
                pending.playerId,
                new CasinoWireCodec.SlotView(
                        "RESULT", pending.stakeMinor, r[0].ordinal(), r[1].ordinal(), r[2].ordinal(),
                        result.peka(), (int) result.profitMultiplier(),
                        formatTicketBonusLabel(result)));
        if (pending.show != null) {
            try {
                pending.show.onSettled(online, result);
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("slot onSettled show failed: " + ex.getMessage());
            }
        }
        if (result.coinWin()) {
            online.sendMessage(
                    "§a当たり! " + result.displayLine() + "  ×" + result.profitMultiplier()
                            + "  受け取り " + BlackjackMath.formatMinor(payout, scale) + "（賭け金込み）");
        } else {
            online.sendMessage(
                    "§7はずれ  " + result.displayLine() + "  賭け金 "
                            + BlackjackMath.formatMinor(pending.stakeMinor, scale) + " 没収");
        }
        if (result.hasTicketBonus() || row.ticketCountToGrant() > 0) {
            StringBuilder extras = new StringBuilder("§eおまけ");
            for (GachaTicketItems.Rarity rarity : result.ticketBonuses()) {
                extras.append(' ').append(GachaJaNames.ticketRarity(rarity)).append('×')
                        .append(SlotMath.TICKET_PAYOUT);
            }
            if (extras.length() > 4) {
                online.sendMessage(extras.toString());
            }
        }
        if (!pending.skipSettleFx) {
            if (result.coinWin()) {
                SlotFx.win(plugin, online, online.getLocation(), result);
            }
            if (result.hasTicketBonus()) {
                SlotFx.ticketBonus(plugin, online, online.getLocation(), result);
            }
        }
        int multBps = result.coinWin() ? (int) (result.profitMultiplier() * 100L) : 0;
        long baseReturn = result.coinWin() ? payout : 0L;
        long totalReturn = baseReturn + confirmedJp;
        CasinoJuice.Tier tier =
                result.coinWin()
                        ? CasinoJuice.classifyWin(multBps, confirmedJp)
                        : CasinoJuice.Tier.LOSS;
        String title =
                confirmedJp > 0L
                        ? "★ SLOT JACKPOT!! " + result.displayLine()
                        : (result.coinWin()
                                ? "🎰 " + result.displayLine() + " ×" + result.profitMultiplier()
                                : "🎰 " + result.displayLine() + " (ハズレ)");
        String sub =
                result.coinWin()
                        ? "+" + BlackjackMath.formatMinor(totalReturn, scale) + " コイン"
                        : "-" + BlackjackMath.formatMinor(pending.stakeMinor, scale) + " コイン";
        if (confirmedJp > 0L) {
            CasinoJuice.playWinFx(
                    plugin, online, CasinoJuice.Tier.JACKPOT, "SLOT", totalReturn, confirmedJp, 0, scale);
        }
        eventSink.onJuiceEvent(
                pending.playerId, tier, title, sub, totalReturn,
                result.coinWin() ? (totalReturn - pending.stakeMinor) : -pending.stakeMinor,
                confirmedJp, multBps);
        eventSink.onStateChanged(pending.playerId, title + " " + sub);
    }

    /**
     * Called when reel animation completes or GUI closes. Idempotent. In the ledger path legs
     * already fired at SPINNING_HELD freeze, so this is a state-confirmation no-op.
     */
    public void settle(UUID playerId) {
        // Ledger legs are authoritative and already fired at SPINNING_HELD freeze; settle() is a
        // state-confirmation no-op in every mode (no legacy settle path remains reachable).
        if (pendingByPlayer.containsKey(playerId)) {
            plugin.getLogger()
                    .fine("slot settle() state-check only (ledger legs authoritative) player=" + playerId);
        }
    }

    static CompletableFuture<Void> buildSettleChain(
            CurrencyService currency,
            ControlContext ctx,
            CurrencyId currencyId,
            UUID treasury,
            UUID playerId,
            OperationId holdOp,
            boolean coinWin,
            long extraMinor,
            AtomicBoolean holdSettled) {
        String holdKey = holdSettleKey(holdOp, coinWin);
        if (coinWin) {
            CompletableFuture<Void> chain =
                    requireOk(
                                    currency.releaseHoldAsync(
                                            new CurrencyService.ReleaseRequest(
                                                    new IdempotencyKey(holdKey),
                                                    holdOp,
                                                    ctx)),
                                    "slot-release")
                            .thenRun(() -> holdSettled.set(true));
            if (extraMinor > 0L) {
                long extraPay = extraMinor;
                chain =
                        chain.thenCompose(
                                ignored ->
                                        requireOk(
                                                currency.transferAsync(
                                                        new CurrencyService.TransferRequest(
                                                                new IdempotencyKey(
                                                                        "slot-win-"
                                                                                + playerId
                                                                                + "-"
                                                                                + holdOp.value()),
                                                                new PlayerId(treasury.toString()),
                                                                new PlayerId(playerId.toString()),
                                                                Money.ofMinor(currencyId, extraPay),
                                                                ctx,
                                                                "slot_win")),
                                                "slot-win-transfer"));
            }
            return chain;
        }
        return requireOk(
                        currency.captureHoldAsync(
                                new CurrencyService.CaptureRequest(
                                        new IdempotencyKey(holdKey),
                                        holdOp,
                                        ctx)),
                        "slot-capture")
                .thenRun(() -> holdSettled.set(true));
    }

    static String holdSettleKey(OperationId holdOp, boolean coinWin) {
        return (coinWin ? "slot-rel-" : "slot-cap-") + holdOp.value();
    }

    enum SettlementView {
        OK,
        HOLD_FAILED,
        WIN_TRANSFER_FAILED
    }

    static SettlementView classifySettlement(boolean coinWin, boolean holdSettled, Throwable settleErr) {
        if (settleErr == null) {
            return SettlementView.OK;
        }
        if (coinWin && holdSettled) {
            return SettlementView.WIN_TRANSFER_FAILED;
        }
        return SettlementView.HOLD_FAILED;
    }

    public void onGuiClosed(UUID playerId) {
        settle(playerId);
    }

    public void recoverOrphanHolds(Player player) {
        if (player == null) {
            return;
        }
        // B-248: automatic orphan release/refund is abolished in every mode. Ledger residues are
        // frozen by startup recovery (3a); Core-side orphans are left for manual reconciliation.
        plugin.getLogger()
                .fine(
                        "slot orphan scan skipped (no automatic release) player="
                                + player.getUniqueId());
    }

    static boolean shouldRunUiOnMain(boolean primaryThread, boolean pluginEnabled) {
        return primaryThread || pluginEnabled;
    }

    private boolean runOnMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return true;
        }
        if (!shouldRunUiOnMain(false, plugin.isEnabled())) {
            return false;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Delivers a leg completion to the main thread and guarantees the spin terminates: if the
     * task cannot be scheduled, or throws while running, the pending spin is finished (pending
     * removed + SPIN lock released). Ledger rows are left durable for startup recovery; this
     * never settles them. Returns false only when the task could not be scheduled.
     */
    private boolean runOnMainFinishing(PendingSpin pending, Runnable task) {
        boolean scheduled =
                runOnMain(
                        () -> {
                            try {
                                task.run();
                            } catch (RuntimeException ex) {
                                plugin.getLogger()
                                        .log(
                                                Level.SEVERE,
                                                "slot main-thread completion failed spin="
                                                        + (pending == null ? "?" : pending.spinId),
                                                ex);
                                finishPending(pending);
                            }
                        });
        if (!scheduled) {
            plugin.getLogger()
                    .severe(
                            "slot completion could not be delivered to main thread spin="
                                    + (pending == null ? "?" : pending.spinId));
            finishPending(pending);
        }
        return scheduled;
    }

    private void retryHold(ActiveEconomy eco, OperationId holdOp, boolean release) {
        executeRetryHold(eco.currency, eco.ctx, holdOp, release, plugin.getLogger());
    }

    static CompletableFuture<Void> executeRetryHold(
            CurrencyService currency,
            ControlContext ctx,
            OperationId holdOp,
            boolean release,
            Logger logger) {
        IdempotencyKey key = new IdempotencyKey(holdSettleKey(holdOp, release));
        return requireOk(
                        release
                                ? currency.releaseHoldAsync(
                                        new CurrencyService.ReleaseRequest(key, holdOp, ctx))
                                : currency.captureHoldAsync(
                                        new CurrencyService.CaptureRequest(key, holdOp, ctx)),
                        release ? "slot-release-retry" : "slot-capture-retry")
                .whenComplete(
                        (ok, err) -> {
                            if (err != null && logger != null) {
                                logger.warning(
                                        "slot hold retry failed "
                                                + holdOp.value()
                                                + " "
                                                + err.getMessage());
                            }
                        });
    }

    private static CompletableFuture<Void> requireOk(
            CompletableFuture<CurrencyService.PostingResult> future, String what) {
        return future.thenCompose(
                result -> {
                    if (result == null || result.errorCode() != FuguErrorCode.OK) {
                        return CompletableFuture.failedFuture(
                                new IllegalStateException(
                                        what
                                                + " "
                                                + (result == null ? "null" : result.errorCode().name())));
                    }
                    return CompletableFuture.completedFuture(null);
                });
    }

    private ActiveEconomy economy() {
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            return null;
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return null;
        }
        return new ActiveEconomy(currencyRsp.getProvider(), status.adoptedContext().get());
    }

    record ActiveEconomy(CurrencyService currency, ControlContext ctx) {}

    static final class PendingSpin {
        final UUID playerId;
        final long stakeMinor;
        final OperationId hold;
        final SlotMath.SpinResult result;
        final ActiveEconomy eco;
        final boolean skipSettleFx;
        final String spinId;
        final String wagerReservationId;
        final SpinShow show;
        boolean settled;

        PendingSpin(
                UUID playerId,
                long stakeMinor,
                OperationId hold,
                SlotMath.SpinResult result,
                ActiveEconomy eco,
                boolean skipSettleFx,
                String spinId,
                String wagerReservationId,
                SpinShow show) {
            this.playerId = playerId;
            this.stakeMinor = stakeMinor;
            this.hold = hold;
            this.result = result;
            this.eco = eco;
            this.skipSettleFx = skipSettleFx;
            this.spinId = spinId;
            this.wagerReservationId = wagerReservationId;
            this.show = show;
        }
    }

}
