package dev.fugu.gacha;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.gacha.GachaWireCodec.BandHint;
import dev.fugu.gacha.GachaWireCodec.CodexEntry;
import dev.fugu.gacha.GachaWireCodec.GachaAction;
import dev.fugu.gacha.GachaWireCodec.GachaSnapshot;
import dev.fugu.gacha.GachaWireCodec.HistoryEntry;
import dev.fugu.gacha.GachaWireCodec.PullOutcome;
import dev.fugu.gacha.GachaWireCodec.TicketStock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Bidirectional Companion bridge for Fugu Gacha Reborn over {@code fugu:gacha_s2c} ({@code FGC1}
 * v1) and {@code fugu:gacha_c2s} ({@code FGK1} v1).
 */
public final class GachaCompanionBridge implements Listener, PluginMessageListener {
    public static final long ACTION_COOLDOWN_MS = 150L;

    /**
     * B-279 B-4 contract (design §3.2): balance fetch outcome for snapshot assembly. {@code ok}
     * distinguishes a genuine zero balance from a failed/unavailable fetch; {@code playerBalance}
     * produces this and {@code buildSnapshot} sets S2C {@code balanceOk}/{@code balanceMinor}
     * from it.
     */
    public record BalanceResult(boolean ok, long amountMinor) {
        public static BalanceResult ok(long amountMinor) {
            return new BalanceResult(true, Math.max(0L, amountMinor));
        }

        public static BalanceResult unavailable() {
            return new BalanceResult(false, 0L);
        }
    }

    private static final class SessionState {
        boolean open;
        GachaTicketItems.Rarity selectedRarity = GachaTicketItems.Rarity.COMMON;
        String animPhase = "IDLE";
        String showcaseTier = "COMMON";
        boolean fakeoutUpgrade;
        boolean pityTriggered;
        boolean freeSpinTriggered;
        boolean pendingSpin;
        List<String> reelStripMaterials = List.of();
        List<PullOutcome> outcomes = List.of();
        String notice = "";
        long seq;
        long eventId;
        long lastActionMs;
        long connectionEpoch;
        long screenGen;
        String lastAckRequestId = "";
        String lastAckStatus = "";
        String lastSelectionRequestId = "";
        String confirmedSessionKey = "";
        String companionSessionKey = "";
        String pendingAckRequestId = "";
    }

    private final JavaPlugin plugin;
    private final GachaPullService pullService;
    private final GachaMenuGui menuGui;
    private final CurrencyId currencyId;
    private final int scale;
    private final Set<UUID> classicOptOut = ConcurrentHashMap.newKeySet();
    private final Map<UUID, SessionState> sessions = new ConcurrentHashMap<>();
    private final AtomicLong eventCounter = new AtomicLong(1L);
    private final AtomicLong connectionCounter = new AtomicLong(1L);
    private volatile GachaLedgerDb ledger;
    private volatile GachaDropPityPolicy dropPityPolicy;

    /** B-248: bind ledger + drop-pity policy for durable companion requests and snapshot tail. */
    public void bindLedger(GachaLedgerDb ledgerDb, GachaDropPityPolicy policy) {
        this.ledger = ledgerDb;
        this.dropPityPolicy = policy;
    }

    private boolean ledgerBacked() {
        return ledger != null && ledger.isOpen() && !ledger.isFailClosed();
    }

    /** Screen-gen strict match: client gen 0 (legacy) passes; otherwise exact equality required. */
    static boolean screenGenMatches(long serverGen, long clientGen) {
        return clientGen == 0L || serverGen == clientGen;
    }

    /**
     * Session-origin gate matrix (design contract 4.4): COMPANION-origin sessions may reroll
     * directly; CLASSIC / LEGACY_CLASSIC sessions require a prior CONFIRM_SESSION for the same
     * session key. Legacy clients (no caps) keep the pre-B-248 direct path.
     */
    static boolean rerollOriginAllowed(
            boolean newClient, String companionSessionKey, String confirmedSessionKey, String sessionKey) {
        if (!newClient) {
            return true;
        }
        if (sessionKey == null || sessionKey.isEmpty()) {
            return false;
        }
        return sessionKey.equals(companionSessionKey) || sessionKey.equals(confirmedSessionKey);
    }

    public GachaCompanionBridge(
            JavaPlugin plugin, GachaPullService pullService, GachaMenuGui menuGui) {
        this.plugin = plugin;
        this.pullService = pullService;
        this.menuGui = menuGui;
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.scale = plugin.getConfig().getInt("currency-scale", 2);
    }

    public void start() {
        plugin.getServer()
                .getMessenger()
                .registerOutgoingPluginChannel(plugin, GachaWireCodec.S2C_CHANNEL);
        plugin.getServer()
                .getMessenger()
                .registerIncomingPluginChannel(plugin, GachaWireCodec.C2S_CHANNEL, this);
    }

    public void stop() {
        plugin.getServer()
                .getMessenger()
                .unregisterOutgoingPluginChannel(plugin, GachaWireCodec.S2C_CHANNEL);
        plugin.getServer()
                .getMessenger()
                .unregisterIncomingPluginChannel(plugin, GachaWireCodec.C2S_CHANNEL, this);
        sessions.clear();
    }

    public boolean isClassic(UUID playerId) {
        return playerId != null && classicOptOut.contains(playerId);
    }

    public void setClassic(UUID playerId, boolean classic) {
        if (playerId == null) {
            return;
        }
        if (classic) {
            classicOptOut.add(playerId);
            sessions.remove(playerId);
        } else {
            classicOptOut.remove(playerId);
        }
    }

    public boolean isCompanionListening(Player player) {
        return player != null
                && player.isOnline()
                && player.getListeningPluginChannels().contains(GachaWireCodec.S2C_CHANNEL)
                && !classicOptOut.contains(player.getUniqueId());
    }

    public void open(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!isCompanionListening(player)) {
            menuGui.open(player);
            return;
        }
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        st.open = true;
        st.animPhase = "IDLE";
        st.notice = "";
        // connectionEpoch is assigned once per PlayerJoin (onJoin) and stays fixed for the whole
        // connection; the initial server push carries (epoch, screenGen=0) until OPEN adopts a gen.
        if (st.connectionEpoch <= 0L) {
            st.connectionEpoch = connectionCounter.getAndIncrement();
        }
        selectDefaultRarityIfEmpty(player, st);
        pushSnapshot(player, st);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        SessionState st =
                sessions.computeIfAbsent(event.getPlayer().getUniqueId(), k -> new SessionState());
        if (st.connectionEpoch <= 0L) {
            st.connectionEpoch = connectionCounter.getAndIncrement();
        }
    }

    public void close(Player player) {
        if (player == null) {
            return;
        }
        SessionState st = sessions.get(player.getUniqueId());
        if (st != null && st.open) {
            st.open = false;
            st.pendingSpin = false;
            if (player.isOnline()) {
                pushSnapshot(player, st);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        sessions.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!GachaWireCodec.C2S_CHANNEL.equals(channel) || player == null || !player.isOnline()) {
            return;
        }
        if (!player.hasPermission("fugu.gacha.use")) {
            return;
        }
        final GachaAction action;
        try {
            action = GachaWireCodec.decodeActionC2S(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().log(Level.FINE, "bad gacha_c2s from " + player.getName(), ex);
            return;
        }
        SessionState st = sessions.computeIfAbsent(player.getUniqueId(), k -> new SessionState());
        String type = action.type();
        if ("CLOSE".equals(type) && !st.open) {
            return;
        }
        boolean activeClose = "CLOSE".equals(type) && st.open;
        long now = System.currentTimeMillis();
        if (!activeClose) {
            if (now - st.lastActionMs < ACTION_COOLDOWN_MS) {
                return;
            }
            st.lastActionMs = now;
        }
        handleAction(player, st, action);
    }

    /**
     * B-248 pre-gates (design contract 4.4): durable request-ledger inquiry vs execution,
     * screenGen strict match (RESUME rebinds), and expectedCostMinor total pinning. Returns false
     * when the action must not execute (snapshot already pushed where appropriate).
     */
    private boolean preGate(Player player, SessionState st, GachaAction action) {
        String type = action.type();
        boolean durableAction = GachaLedgerDb.isDurableCompanionAction(type);
        boolean validRequestId = GachaWireCodec.isValidRequestId(action.requestId());
        // 1) Read-only inquiry (no state change, never re-executes).
        if (durableAction && validRequestId && ledgerBacked()) {
            try {
                Optional<GachaLedgerDb.CompanionRequestRow> existing =
                        ledger.getCompanionRequest(player.getUniqueId().toString(), action.requestId());
                if (existing.isPresent()) {
                    GachaLedgerDb.CompanionRequestRow row = existing.get();
                    st.lastAckRequestId = action.requestId();
                    String fingerprint = GachaWireCodec.requestFingerprint(action);
                    if (!fingerprint.equals(row.requestFingerprint())) {
                        st.lastAckStatus = "REJECTED_DEFINITIVE";
                        st.notice = "REQUEST_ID_CONFLICT";
                    } else {
                        st.lastAckStatus = row.ackStatus();
                        st.notice = "";
                    }
                    pushSnapshot(player, st);
                    return false;
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "companion request inquiry failed", ex);
                st.notice = "処理を記録できませんでした";
                pushSnapshot(player, st);
                return false;
            }
        }
        boolean newClient = action.isNewClient();
        // 2) New-client required fields: reject without creating any ledger row (no legacy degrade).
        if (newClient) {
            boolean missingCost =
                    (type.equals("PULL_COIN") || type.equals("BUY_TICKET") || type.startsWith("REROLL_"))
                            && action.expectedCostMinor() < 0L;
            boolean missingSession =
                    (type.equals("CONFIRM_SESSION") || type.startsWith("REROLL_"))
                            && (action.expectedSessionId() == null
                                    || action.expectedSessionId().isEmpty()
                                    || action.expectedSessionVersion() < 0L);
            if ((durableAction && !validRequestId)
                    || missingCost
                    || missingSession
                    || (!type.equals("OPEN") && action.screenGen() <= 0L)) {
                st.notice = "MISSING_REQUIRED_FIELD";
                pushSnapshot(player, st);
                return false;
            }
        }
        // 3) Screen generation gate (OPEN excluded; RESUME adopts nothing here).
        if (!type.equals("OPEN")) {
            boolean genMismatch = newClient
                    ? action.screenGen() != st.screenGen
                    : (action.screenGen() != 0L && action.screenGen() != st.screenGen);
            if (genMismatch) {
                st.notice = "STALE_OR_UNADOPTED_SCREEN_GEN";
                pushSnapshot(player, st);
                return false;
            }
        }
        // 4) Execution locks: all pre-validation happens BEFORE any PENDING row exists
        //    (the business TX creates it together with the reservation).
        UUID pid = player.getUniqueId();
        boolean spinWatch = type.equals("PULL_COIN") || type.equals("OPEN_TICKET")
                || type.equals("OPEN_MULTI") || type.equals("BUY_TICKET")
                || type.equals("CLAIM") || type.equals("CONFIRM_SESSION") || type.startsWith("REROLL_");
        if (spinWatch && (st.pendingSpin || pullService.isBusy(pid))) {
            st.notice = "ガチャ処理中です — 少し待ってからもう一度";
            pushSnapshot(player, st);
            return false;
        }
        if ((type.equals("PULL_COIN") || type.equals("OPEN_TICKET") || type.equals("OPEN_MULTI"))
                && pullService.sessions().get(pid) != null) {
            st.notice = "未完了のガチャがあります — /gacha resume";
            pushSnapshot(player, st);
            return false;
        }
        if (durableAction && pullService.hasBlockingLedgerState(pid)) {
            st.notice = "未確定の処理があります — 運営確認中です";
            pushSnapshot(player, st);
            return false;
        }
        // 5) Expected total-cost pinning.
        long expected = expectedCostMinor(player, st, action);
        if (expected >= 0L && action.expectedCostMinor() >= 0L
                && expected != action.expectedCostMinor()) {
            st.notice = "金額が一致しません（再表示からやり直してください）";
            pushSnapshot(player, st);
            return false;
        }
        if (durableAction && validRequestId) {
            st.pendingAckRequestId = action.requestId();
        }
        return true;
    }

    private GachaPullService.CompanionTxContext companionCtxOf(GachaAction action, SessionState st) {
        if (!GachaWireCodec.isValidRequestId(action.requestId())) {
            return null;
        }
        return new GachaPullService.CompanionTxContext(
                action.requestId(), st.connectionEpoch, action.screenGen(), action.type(),
                GachaWireCodec.requestFingerprint(action), action.isNewClient());
    }

    private void rejectPendingAck(SessionState st, Player player) {
        if (!st.pendingAckRequestId.isEmpty() && ledgerBacked()) {
            try {
                ledger.updateCompanionAck(
                        player.getUniqueId().toString(), st.pendingAckRequestId, "PENDING",
                        "REJECTED_DEFINITIVE", "{\"error\":\"pregate\"}");
                st.lastAckRequestId = st.pendingAckRequestId;
                st.lastAckStatus = "REJECTED_DEFINITIVE";
            } catch (RuntimeException ignored) {
                // best effort ack path
            }
            st.pendingAckRequestId = "";
        }
    }

    private void completePendingAck(SessionState st, Player player, boolean ok) {
        if (!st.pendingAckRequestId.isEmpty() && ledgerBacked()) {
            String status = ok ? "OK" : "REJECTED_DEFINITIVE";
            try {
                ledger.updateCompanionAck(
                        player.getUniqueId().toString(), st.pendingAckRequestId, "PENDING", status, "{}");
                st.lastAckRequestId = st.pendingAckRequestId;
                st.lastAckStatus = status;
            } catch (RuntimeException ignored) {
                // best effort ack path
            }
            st.pendingAckRequestId = "";
        }
    }

    private static String derivedTargetRecordId(UUID playerId, GachaAction action) {
        String pid = playerId.toString();
        String req = action.requestId();
        return switch (action.type()) {
            case "PULL_COIN", "BUY_TICKET", "REROLL_ITEM", "REROLL_ENCHANT", "REROLL_LEVEL",
                    "REROLL_FULL" -> GachaLedgerDb.derivedChargeIdemKey(pid, req);
            case "OPEN_TICKET", "OPEN_MULTI" -> GachaLedgerDb.derivedTicketAttemptId(pid, req);
            case "CLAIM" -> GachaLedgerDb.derivedClaimAttemptId(pid, req);
            case "CONFIRM_SESSION" -> GachaLedgerDb.derivedConfirmIdempotencyKey(pid, req);
            default -> "";
        };
    }

    private long expectedCostMinor(Player player, SessionState st, GachaAction action) {
        return switch (action.type()) {
            case "PULL_COIN" -> pullService.pullCostMinor();
            case "BUY_TICKET" -> {
                int n = action.count() <= 0 ? 1 : action.count();
                yield pullService.unitCostMinor() * (long) n;
            }
            case "REROLL_ITEM", "REROLL_ENCHANT", "REROLL_LEVEL", "REROLL_FULL" -> {
                GachaSessionStore.Session session = pullService.sessions().get(player.getUniqueId());
                GachaTicketItems.Rarity rarity =
                        session == null
                                ? st.selectedRarity
                                : GachaPullService.parseRarity(session.ticketRarity())
                                        .orElse(st.selectedRarity);
                GachaRerollMode mode =
                        switch (action.type()) {
                            case "REROLL_ITEM" -> GachaRerollMode.ITEM;
                            case "REROLL_ENCHANT" -> GachaRerollMode.ENCHANT;
                            case "REROLL_LEVEL" -> GachaRerollMode.LEVEL;
                            default -> GachaRerollMode.FULL;
                        };
                yield pullService.rerollCostMinor(rarity, mode);
            }
            default -> -1L;
        };
    }

    private static String sessionKeyOf(GachaSessionStore.Session session) {
        return session == null ? "" : session.sessionId();
    }

    private void handleAction(Player player, SessionState st, GachaAction action) {
        if (!preGate(player, st, action)) {
            return;
        }
        switch (action.type()) {
            case "OPEN" -> {
                if (action.isNewClient()) {
                    long gen = action.screenGen();
                    if (gen > st.screenGen) {
                        st.screenGen = gen;
                    } else if (!(gen == st.screenGen && gen > 0L)) {
                        st.notice = "STALE_OR_UNADOPTED_SCREEN_GEN";
                        pushSnapshot(player, st);
                        return;
                    }
                    st.open = true;
                    st.animPhase = "IDLE";
                    st.notice = "";
                    st.lastSelectionRequestId = "";
                } else {
                    st.open = true;
                    st.animPhase = "IDLE";
                    st.notice = "";
                    st.lastSelectionRequestId = "";
                    st.screenGen++;
                }
                Optional<GachaTicketItems.Rarity> req = GachaPullService.parseRarity(action.rarity());
                if (req.isPresent()) {
                    st.selectedRarity = req.get();
                } else {
                    selectDefaultRarityIfEmpty(player, st);
                }
                pushSnapshot(player, st);
            }
            case "SELECT_RARITY" -> {
                Optional<GachaTicketItems.Rarity> req = GachaPullService.parseRarity(action.rarity());
                if (req.isPresent()) {
                    st.selectedRarity = req.get();
                    st.notice = "";
                } else {
                    st.notice = "不明なチケットレアです";
                }
                if (GachaWireCodec.isValidRequestId(action.requestId())) {
                    st.lastSelectionRequestId = action.requestId();
                } else {
                    st.lastSelectionRequestId = "";
                }
                pushSnapshot(player, st);
            }
            case "PULL_COIN" -> {
                if (st.pendingSpin || pullService.isBusy(player.getUniqueId())) {
                    st.notice = "ガチャ処理中です — 少し待ってからもう一度";
                    pushSnapshot(player, st);
                    return;
                }
                st.open = true;
                st.selectedRarity = GachaTicketItems.Rarity.COMMON;
                st.animPhase = "SPINNING";
                st.pendingSpin = true;
                st.notice = "コインガチャ抽選中…";
                pushSnapshot(player, st);
                pullService.pullCommonForCompanion(
                        player,
                        result -> {
                            st.pendingSpin = false;
                            applyPullResult(player, st, result);
                        },
                        companionCtxOf(action, st));
            }
            case "OPEN_TICKET" -> {
                if (st.pendingSpin || pullService.isBusy(player.getUniqueId())) {
                    st.notice = "ガチャ処理中です — 少し待ってからもう一度";
                    pushSnapshot(player, st);
                    return;
                }
                GachaTicketItems.Rarity target = resolveTargetRarity(action.rarity(), st);
                if (target == null) {
                    st.notice = "不明なチケットレアです";
                    pushSnapshot(player, st);
                    return;
                }
                st.open = true;
                st.selectedRarity = target;
                pullService.openTicketBatch(
                        player, target, 1, result -> applyPullResult(player, st, result),
                        companionCtxOf(action, st));
            }
            case "OPEN_MULTI" -> {
                if (st.pendingSpin || pullService.isBusy(player.getUniqueId())) {
                    st.notice = "ガチャ処理中です — 少し待ってからもう一度";
                    pushSnapshot(player, st);
                    return;
                }
                GachaTicketItems.Rarity target = resolveTargetRarity(action.rarity(), st);
                if (target == null) {
                    st.notice = "不明なチケットレアです";
                    pushSnapshot(player, st);
                    return;
                }
                st.open = true;
                st.selectedRarity = target;
                int requested =
                        action.count() <= 0 ? GachaPullService.MAX_MULTI_OPEN : action.count();
                int effective =
                        target == GachaTicketItems.Rarity.GOKUJO
                                ? Math.max(2, requested)
                                : GachaPullService.clampBatchCount(requested);
                pullService.openTicketBatch(
                        player, target, effective, result -> applyPullResult(player, st, result),
                        companionCtxOf(action, st));
            }
            case "BUY_TICKET" -> {
                int amount =
                        action.count() == 5
                                ? 5
                                : (action.count() >= 1
                                                && action.count() <= GachaPullService.TICKET_SHOP_DAILY_CAP
                                        ? action.count()
                                        : 1);
                String capturedPeriod = pullService.currentShopPeriod();
                int beforeBought = pullService.boughtInPeriod(player.getUniqueId(), capturedPeriod);
                pullService.buyCommonTicket(
                        player,
                        amount,
                        () -> {
                            if (player.isOnline() && st.open) {
                                int afterBought = pullService.boughtInPeriod(player.getUniqueId(), capturedPeriod);
                                int delta = afterBought - beforeBought;
                                if (delta > 0) {
                                    st.notice =
                                            "コモンチケット ×"
                                                    + delta
                                                    + " 購入！（今日 "
                                                    + afterBought
                                                    + "/"
                                                    + pullService.dailyCap()
                                                    + "）";
                                } else {
                                    st.notice = "購入できませんでした（残高または日次上限を確認）";
                                }
                                completePendingAck(st, player, delta > 0);
                                pushSnapshot(player, st);
                            }
                        },
                        companionCtxOf(action, st));
            }
            case "CLAIM" -> {
                // B-03: split claimable vs confirmation-pending (verifying/frozen) counts. The
                // frozen share is captured BEFORE the claim so rows just dispatched by this
                // CLAIM (now verifying) are not misreported as pre-existing frozen residue.
                PendingSplit before = pendingSplitFor(player.getUniqueId());
                int claimed = pullService.claimPending(player, companionCtxOf(action, st));
                PendingSplit after = pendingSplitFor(player.getUniqueId());
                st.notice = claimNotice(claimed, after.claimable(), after.frozen(), before.frozen());
                pushSnapshot(player, st);
            }
            case "RESUME" -> {
                GachaSessionStore.Session resumeSession = pullService.sessions().get(player.getUniqueId());
                if (st.pendingSpin || pullService.isBusy(player.getUniqueId())) {
                    st.notice = "ガチャ処理中です — 少し待ってからもう一度";
                    pushSnapshot(player, st);
                } else if (resumeSession == null) {
                    st.notice = "再開できるガチャはありません";
                    pushSnapshot(player, st);
                } else if (resumeSession.legacyLocked()
                        || "LEGACY_CLASSIC".equals(resumeSession.origin())) {
                    st.notice = "旧セッションがあります。/gacha resume で確定受取してください";
                    pushSnapshot(player, st);
                } else if (!"COMPANION".equals(resumeSession.origin())) {
                    st.notice = "クラシック未受取あり。/gacha resume で再開してください";
                    pushSnapshot(player, st);
                } else {
                    // COMPANION: rebind screen generation server-side and re-display the reveal.
                    pullService.rebindCompanionSessionScreenGen(player.getUniqueId(), st.screenGen);
                    st.open = true;
                    st.pendingSpin = false;
                    st.animPhase = "REVEAL";
                    st.outcomes = List.of(pullService.sessionOutcome(resumeSession));
                    st.notice = "";
                    pushSnapshot(player, st);
                }
            }
            case "CLASSIC" -> {
                if (st.pendingSpin || pullService.isBusy(player.getUniqueId())) {
                    st.notice = "ガチャ処理中です — 少し待ってからもう一度";
                    pushSnapshot(player, st);
                } else {
                    st.open = false;
                    st.pendingSpin = false;
                    pushSnapshot(player, st);
                    menuGui.open(player);
                }
            }
            case "CLOSE" -> {
                st.open = false;
                st.pendingSpin = false;
                pushSnapshot(player, st);
            }
            case "CONFIRM_SESSION" -> {
                GachaSessionStore.Session session = pullService.sessions().get(player.getUniqueId());
                if (session == null) {
                    st.notice = "確定できるセッションがありません";
                } else if (session.legacyLocked() || "LEGACY_CLASSIC".equals(session.origin())) {
                    st.notice = "LEGACY_SESSION_LOCKED";
                } else if (!"COMPANION".equals(session.origin())) {
                    st.notice = "SESSION_ORIGIN_CLASSIC_ONLY";
                } else if (!session.sessionId().equals(action.expectedSessionId())
                        || session.version() != action.expectedSessionVersion()) {
                    st.notice = "SESSION_VERSION_MISMATCH";
                } else {
                    String error =
                            pullService.confirmCompanionSession(
                                    player, session.sessionId(), session.version(),
                                    companionCtxOf(action, st));
                    st.notice = error == null ? "" : error;
                    if (error == null) {
                        st.confirmedSessionKey = session.sessionId();
                        if (GachaWireCodec.isValidRequestId(action.requestId())) {
                            st.lastAckRequestId = action.requestId();
                            st.lastAckStatus = "OK";
                        }
                    } else if (GachaWireCodec.isValidRequestId(action.requestId())) {
                        st.lastAckRequestId = action.requestId();
                        st.lastAckStatus = "REJECTED_DEFINITIVE";
                    }
                }
                pushSnapshot(player, st);
            }
            case "REROLL_ITEM" -> handleReroll(player, st, GachaRerollMode.ITEM, action);
            case "REROLL_ENCHANT" -> handleReroll(player, st, GachaRerollMode.ENCHANT, action);
            case "REROLL_LEVEL" -> handleReroll(player, st, GachaRerollMode.LEVEL, action);
            case "REROLL_FULL" -> handleReroll(player, st, GachaRerollMode.FULL, action);
            default -> {}
        }
        boolean asyncAck =
                action.type().startsWith("REROLL_")
                        || switch (action.type()) {
                            case "PULL_COIN", "OPEN_TICKET", "OPEN_MULTI", "BUY_TICKET",
                                    "CONFIRM_SESSION" -> true;
                            default -> false;
                        };
        if (!asyncAck) {
            boolean ok = !"確定できるセッションがありません".equals(st.notice);
            completePendingAck(st, player, ok);
        }
    }

    private void handleReroll(
            Player player, SessionState st, GachaRerollMode mode, GachaAction action) {
        if (st.pendingSpin || pullService.isBusy(player.getUniqueId())) {
            st.notice = "ガチャ処理中です — 少し待ってからもう一度";
            pushSnapshot(player, st);
            return;
        }
        GachaSessionStore.Session session = pullService.sessions().get(player.getUniqueId());
        if (session == null || !session.revealed() || session.rerollUsed() || !pullService.rerollEnabled()) {
            st.notice = "再抽選できる結果がありません";
            pushSnapshot(player, st);
            return;
        }
        if (session.legacyLocked() || "LEGACY_CLASSIC".equals(session.origin())) {
            st.notice = "LEGACY_SESSION_LOCKED";
            pushSnapshot(player, st);
            return;
        }
        boolean newClient = action.isNewClient();
        if (newClient && !"COMPANION".equals(session.origin())) {
            st.notice = "SESSION_ORIGIN_CLASSIC_ONLY";
            pushSnapshot(player, st);
            return;
        }
        if (!newClient
                && !rerollOriginAllowed(
                        false, st.companionSessionKey, st.confirmedSessionKey, sessionKeyOf(session))) {
            st.notice = "先にCONFIRM_SESSIONで確定してください";
            pushSnapshot(player, st);
            return;
        }
        if (newClient) {
            st.pendingSpin = true;
            st.notice = "再抽選中…";
            pushSnapshot(player, st);
            pullService.requestReroll(
                    player, mode, companionCtxOf(action, st),
                    result -> {
                        st.pendingSpin = false;
                        if (GachaWireCodec.isValidRequestId(action.requestId())) {
                            st.lastAckRequestId = action.requestId();
                            st.lastAckStatus =
                                    result != null && result.success() ? "OK" : "REJECTED_DEFINITIVE";
                        }
                        if (result != null && result.success()) {
                            // COMPANION reroll already finalized in the payment TX.
                            st.animPhase = result.outcomes().size() > 1 ? "MULTI_REVEAL" : "REVEAL";
                            st.outcomes = result.outcomes();
                            st.showcaseTier = result.showcaseTier();
                            st.fakeoutUpgrade = result.fakeoutUpgrade();
                            st.pityTriggered = result.pityTriggered();
                            st.freeSpinTriggered = result.freeSpinTriggered();
                            st.reelStripMaterials = result.reelStripMaterials();
                            st.notice = GachaPullService.stripLegacyFormatting(result.notice());
                        } else {
                            st.notice =
                                    result == null
                                            ? "再抽選失敗"
                                            : GachaPullService.stripLegacyFormatting(result.notice());
                        }
                        pushSnapshot(player, st);
                    });
            return;
        }
        st.open = false;
        st.pendingSpin = false;
        pushSnapshot(player, st);
        pullService.requestReroll(player, mode);
    }

    private void applyPullResult(
            Player player, SessionState st, GachaPullService.BatchPullResult result) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (result == null || !result.success()) {
            st.animPhase = "IDLE";
            st.notice =
                    result == null
                            ? "ガチャ失敗"
                            : GachaPullService.stripLegacyFormatting(result.notice());
            completePendingAck(st, player, false);
            pushSnapshot(player, st);
            return;
        }
        GachaSessionStore.Session storeSession = pullService.sessions().get(player.getUniqueId());
        if (storeSession != null) {
            st.companionSessionKey = sessionKeyOf(storeSession);
        }
        completePendingAck(st, player, true);
        st.eventId = eventCounter.getAndIncrement();
        st.animPhase = result.outcomes().size() > 1 ? "MULTI_REVEAL" : "REVEAL";
        st.showcaseTier = result.showcaseTier();
        st.fakeoutUpgrade = result.fakeoutUpgrade();
        st.pityTriggered = result.pityTriggered();
        st.freeSpinTriggered = result.freeSpinTriggered();
        st.reelStripMaterials = result.reelStripMaterials();
        st.outcomes = result.outcomes();
        st.notice = GachaPullService.stripLegacyFormatting(result.notice());
        pushSnapshot(player, st);
    }

    private static GachaTicketItems.Rarity resolveTargetRarity(String rawRarity, SessionState st) {
        if (rawRarity == null || rawRarity.isBlank()) {
            return st.selectedRarity == null ? GachaTicketItems.Rarity.COMMON : st.selectedRarity;
        }
        return GachaPullService.parseRarity(rawRarity).orElse(null);
    }

    private void selectDefaultRarityIfEmpty(Player player, SessionState st) {
        Map<GachaTicketItems.Rarity, Integer> counts = pullService.countAllHeldTickets(player);
        if (st.selectedRarity != null && counts.getOrDefault(st.selectedRarity, 0) > 0) {
            return;
        }
        for (GachaTicketItems.Rarity r : GachaPullService.RARITY_LADDER) {
            if (counts.getOrDefault(r, 0) > 0) {
                st.selectedRarity = r;
                return;
            }
        }
        st.selectedRarity = GachaTicketItems.Rarity.COMMON;
    }

    private GachaSnapshot buildSnapshot(Player player, SessionState st) {
        UUID id = player.getUniqueId();
        GachaTicketItems.Rarity sel =
                st.selectedRarity == null ? GachaTicketItems.Rarity.COMMON : st.selectedRarity;
        Map<GachaTicketItems.Rarity, Integer> counts = pullService.countAllHeldTickets(player);
        List<TicketStock> tickets = new ArrayList<>(GachaPullService.RARITY_LADDER.size());
        for (GachaTicketItems.Rarity rarity : GachaPullService.RARITY_LADDER) {
            tickets.add(
                    new TicketStock(
                            rarity.name(),
                            GachaPullService.stripLegacyFormatting(rarity.rarityLabel()),
                            counts.getOrDefault(rarity, 0),
                            rarityColorRgb(rarity)));
        }
        int pityCount =
                sel == GachaTicketItems.Rarity.GOKUJO ? 0 : pullService.pity().get(id, sel);
        int pityThreshold = pullService.pity().threshold();
        int dailyBought = pullService.boughtToday(id);
        int dailyCap = pullService.dailyCap();
        int pendingCount = pendingCountFor(id);
        BalanceResult balance = playerBalance(player);
        GachaSessionStore.Session resumeSession = pullService.sessions().get(id);
        boolean hasResumeSession = resumeSession != null;
        boolean inFlight = st.pendingSpin || pullService.isBusy(id);
        boolean companionOriginSession =
                resumeSession != null
                        && "COMPANION".equals(resumeSession.origin())
                        && !resumeSession.legacyLocked();
        boolean canReroll =
                companionOriginSession
                        && pullService.rerollEnabled()
                        && resumeSession.revealed()
                        && !resumeSession.rerollUsed();
        GachaTicketItems.Rarity rerollRarity =
                resumeSession != null
                        ? GachaPullService.parseRarity(resumeSession.ticketRarity()).orElse(sel)
                        : sel;
        long rerollItem =
                companionOriginSession
                        ? pullService.rerollCostMinor(rerollRarity, GachaRerollMode.ITEM)
                        : -1L;
        long rerollEnchant =
                companionOriginSession
                        ? pullService.rerollCostMinor(rerollRarity, GachaRerollMode.ENCHANT)
                        : -1L;
        long rerollLevel =
                companionOriginSession
                        ? pullService.rerollCostMinor(rerollRarity, GachaRerollMode.LEVEL)
                        : -1L;
        st.seq++;
        GachaSnapshot snapshot = new GachaSnapshot(
                st.open,
                st.seq,
                st.eventId,
                balance.amountMinor(),
                scale,
                pullService.pullCostMinor(),
                pullService.unitCostMinor(),
                pityCount,
                pityThreshold,
                dailyBought,
                dailyCap,
                pendingCount,
                hasResumeSession,
                inFlight,
                tickets,
                sel.name(),
                st.animPhase,
                st.showcaseTier,
                st.fakeoutUpgrade,
                st.pityTriggered,
                st.freeSpinTriggered,
                st.reelStripMaterials,
                st.outcomes,
                canReroll,
                rerollItem,
                rerollEnchant,
                rerollLevel,
                st.notice);
        // B-248 tail: inclusive pity flag, five drop-pity rows, boot/screen generations, last ack,
        // active-session sentinel, and the FULL reroll total (-1 unavailable / 0 free / >0 paid).
        boolean present = ledgerBacked();
        List<GachaWireCodec.DropPity> pits = new ArrayList<>();
        if (present) {
            for (GachaDropPitySource source : GachaDropPitySource.values()) {
                int streak = 0;
                try {
                    streak = ledger.getMissStreak(id, source);
                } catch (RuntimeException ignored) {
                    streak = 0;
                }
                int threshold =
                        dropPityPolicy == null
                                ? source.defaultThreshold()
                                : dropPityPolicy.threshold(source);
                pits.add(new GachaWireCodec.DropPity(source.name(), streak, threshold));
            }
        }
        long rerollFull =
                (companionOriginSession
                                && pullService.rerollEnabled()
                                && !resumeSession.rerollUsed()
                                && rerollItem >= 0L)
                        ? rerollItem + rerollEnchant + rerollLevel
                        : -1L;
        String activeId = companionOriginSession ? sessionKeyOf(resumeSession) : "";
        long activeVer = companionOriginSession ? resumeSession.version() : -1L;
        // B-279 tail (D-1/B-4/B-8): history/codex exist only when the ledger is open
        // (historyPresent=false on old/non-ledger servers); balanceOk/enchantMaxLevel/bandHints
        // come from the live balance fetch and server config and are always set when available.
        GachaLevelBands bands = safeBands();
        List<BandHint> bandHints = toBandHints(bands);
        int enchantMaxLevel = bands == null ? 0 : bands.enchantMaxLevel();
        List<HistoryEntry> historyEntries = List.of();
        List<CodexEntry> codexEntries = List.of();
        boolean historyLoadFailed = false;
        if (present) {
            try {
                historyEntries = toHistoryEntries(ledger.listRecentPullHistory(id.toString()));
            } catch (RuntimeException ex) {
                // C-05: a failed history read must not masquerade as "no history yet"; the
                // snapshot falls back to historyPresent=false (old UI) below.
                historyLoadFailed = true;
                plugin.getLogger().log(Level.WARNING, "gacha snapshot history load failed", ex);
            }
            try {
                codexEntries =
                        buildCodexEntries(
                                bands,
                                ledger.countDistinctOwnedByRarity(id.toString()),
                                safeGokujoPrizes(),
                                ledger.listWonGokujoPrizeIds(id.toString()),
                                ledger.listWonGokujoPrizeLabels(id.toString()),
                                historyEntries);
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "gacha snapshot codex load failed", ex);
                codexEntries =
                        buildCodexEntries(
                                bands, Map.of(), safeGokujoPrizes(), Set.of(), Set.of(), historyEntries);
            }
        }
        return snapshot
                .withUpsidePityInclusive(true)
                .withDropPities(
                        present,
                        present && dropPityPolicy != null && dropPityPolicy.enabled(),
                        pits)
                .withConnectionEpochScreenGen(st.connectionEpoch, st.screenGen)
                .withLastAck(st.lastAckRequestId, st.lastAckStatus)
                .withActiveSession(activeId, activeVer)
                .withRerollFullCostMinor(rerollFull)
                .withB279Tail(
                        resolveHistoryPresent(present, historyLoadFailed),
                        historyEntries,
                        codexEntries,
                        balance.ok(),
                        enchantMaxLevel,
                        bandHints)
                .withSelectionEcho(st.lastSelectionRequestId);
    }

    private void pushSnapshot(Player player, SessionState st) {
        if (player == null || !player.isOnline()) {
            return;
        }
        try {
            byte[] bytes = GachaWireCodec.encodeSnapshotS2C(buildSnapshot(player, st));
            player.sendPluginMessage(plugin, GachaWireCodec.S2C_CHANNEL, bytes);
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.FINE, "gacha_s2c send skipped for " + player.getName(), ex);
        }
    }

    /**
     * B-279 B-4 (GUX06): balance fetch outcome. Only a fully successful Core read is {@code ok};
     * a missing service/control context, an error result, a null provider/result, or any
     * exception is {@code unavailable()} so the client shows a fetch failure instead of a
     * misleading zero balance.
     */
    private BalanceResult playerBalance(Player player) {
        if (player == null) {
            return BalanceResult.unavailable();
        }
        try {
            RegisteredServiceProvider<CurrencyService> curRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> ctrlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (curRsp == null || ctrlRsp == null
                    || curRsp.getProvider() == null || ctrlRsp.getProvider() == null) {
                return BalanceResult.unavailable();
            }
            ControlPlaneService.StatusResult status = ctrlRsp.getProvider().status();
            if (status == null || status.errorCode() != FuguErrorCode.OK
                    || status.adoptedContext() == null || status.adoptedContext().isEmpty()) {
                return BalanceResult.unavailable();
            }
            ControlContext ctx = status.adoptedContext().get();
            CurrencyService.BalanceResult bal =
                    curRsp.getProvider()
                            .getBalance(
                                    new CurrencyService.BalanceRequest(
                                            new PlayerId(player.getUniqueId().toString()),
                                            currencyId,
                                            ctx));
            if (bal != null && bal.errorCode() == FuguErrorCode.OK && bal.balance().isPresent()) {
                return BalanceResult.ok(bal.balance().get().amountMinor());
            }
        } catch (RuntimeException ignored) {
            // best effort: any failure is reported as balanceOk=false by the caller
        }
        return BalanceResult.unavailable();
    }

    /**
     * B-279 B-3 (GUX05): pending-delivery count with ledger priority. The ledger count wins
     * whenever the ledger is open; the legacy YAML pending store is only the fallback for a
     * closed/unavailable ledger (or a failed ledger read, logged here).
     */
    private int pendingCountFor(UUID playerId) {
        if (ledgerBacked()) {
            try {
                return pendingCountFor(ledger, playerId, () -> pullService.pending().size(playerId));
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "gacha snapshot pending count failed", ex);
            }
        }
        return pullService == null ? 0 : pullService.pending().size(playerId);
    }

    /**
     * Ledger-priority pending count (static seam for tests). A null/closed/fail-closed ledger
     * uses {@code fallback}; a ledger read failure propagates to the caller.
     */
    static int pendingCountFor(
            GachaLedgerDb ledgerDb, UUID playerId, java.util.function.IntSupplier fallback) {
        if (ledgerDb != null && playerId != null && ledgerDb.isOpen() && !ledgerDb.isFailClosed()) {
            long count = ledgerDb.countPendingDeliveries(playerId);
            return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, count));
        }
        return fallback == null ? 0 : fallback.getAsInt();
    }

    /**
     * B-03 split of the pending-delivery total: {@code claimable} rows CLAIM can dispatch now
     * vs {@code frozen} rows that are only verifying / unknown-frozen (operator confirmation).
     */
    record PendingSplit(long claimable, long frozen) {}

    /**
     * B-03 CLAIM guidance text (pure seam for tests). The inventory-shortage wording is used
     * only when claimable rows remain after the claim; when nothing claimable is left but
     * confirmation-pending rows remain, the player is told those await operator confirmation
     * instead of being misled about inventory space.
     */
    static String claimNotice(int claimed, long claimableAfter, long frozenAfter, long frozenBefore) {
        if (claimed > 0) {
            String notice = "未受取 " + claimed + " 件を受け取りました";
            if (frozenBefore > 0L) {
                notice += "（運営確認待ちの未受取 " + frozenBefore + " 件があります）";
            }
            return notice;
        }
        if (claimableAfter > 0L) {
            String notice = "インベントリの空きが足りません（未受取 " + claimableAfter + " 件）";
            if (frozenAfter > 0L) {
                notice += "／運営確認待ち " + frozenAfter + " 件";
            }
            return notice;
        }
        if (frozenAfter > 0L) {
            return "運営確認待ちの未受取があります（" + frozenAfter + " 件）";
        }
        return "未受取はありません";
    }

    /**
     * Ledger-priority pending split for CLAIM guidance. Without an open ledger the legacy YAML
     * pending size is treated as fully claimable (no frozen share), matching the pre-B-03
     * fallback; a failed ledger read is logged and falls back the same way.
     */
    private PendingSplit pendingSplitFor(UUID playerId) {
        if (ledgerBacked()) {
            try {
                long total = ledger.countPendingDeliveries(playerId);
                long claimable = ledger.countClaimableDeliveries(playerId);
                return new PendingSplit(claimable, Math.max(0L, total - claimable));
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "gacha claim pending split failed", ex);
            }
        }
        long legacy = pullService == null ? 0L : pullService.pending().size(playerId);
        return new PendingSplit(Math.max(0L, legacy), 0L);
    }

    private GachaLevelBands safeBands() {
        try {
            return pullService == null ? null : pullService.bands();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private List<GokujoPrizePool.Prize> safeGokujoPrizes() {
        try {
            GokujoPrizePool pool = pullService == null ? null : pullService.gokujoPrizes();
            return pool == null ? List.of() : pool.prizes();
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    /**
     * C-05: {@code historyPresent} is true only when the ledger is open AND the history read
     * actually succeeded; a read failure reports absence (legacy UI) instead of an empty history.
     */
    static boolean resolveHistoryPresent(boolean ledgerPresent, boolean historyLoadFailed) {
        return ledgerPresent && !historyLoadFailed;
    }

    static List<HistoryEntry> toHistoryEntries(List<GachaLedgerDb.PullHistoryRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<HistoryEntry> out = new ArrayList<>(rows.size());
        for (GachaLedgerDb.PullHistoryRow row : rows) {
            if (row == null) {
                continue;
            }
            out.add(
                    new HistoryEntry(
                            row.rarity(),
                            row.itemNameJa(),
                            row.enchantNameJa(),
                            row.enchantLevel() == null ? 0 : row.enchantLevel(),
                            row.tier(),
                            row.source(),
                            row.createdMs(),
                            row.upside(),
                            row.pity(),
                            row.freeSpin(),
                            row.gokujoPrizeLabel()));
        }
        return List.copyOf(out);
    }

    /** One clamp of a raw band edge to {@code [1, enchantMax]}; inverted ranges collapse to 0. */
    private static int[] clampBandEdge(int rawMin, int rawMax, int enchantMax) {
        int lo = Math.max(1, Math.min(rawMin, enchantMax));
        int hi = Math.min(rawMax, enchantMax);
        return lo > hi ? new int[] {0, 0} : new int[] {lo, hi};
    }

    /** Band range for one rarity, mirroring {@code GachaLevelBands} level-list clamping. */
    static BandHint toBandHint(GachaLevelBands bands, GachaTicketItems.Rarity rarity) {
        if (bands == null || rarity == null) {
            return new BandHint(rarity == null ? "" : rarity.name(), 0, 0, 0, 0);
        }
        GachaLevelBands.BandSpec spec = bands.spec(rarity);
        if (spec == null) {
            return new BandHint(rarity.name(), 0, 0, 0, 0);
        }
        int max = bands.enchantMaxLevel();
        int[] main = clampBandEdge(spec.mainMin(), spec.mainMax(), max);
        int[] upside = clampBandEdge(spec.upsideMin(), spec.upsideMax(), max);
        if (upside[0] == 0 && upside[1] == 0) {
            // upsideLevels() collapses an out-of-range upside band to the enchant max (D-028).
            upside = new int[] {max, max};
        }
        return new BandHint(rarity.name(), main[0], main[1], upside[0], upside[1]);
    }

    static List<BandHint> toBandHints(GachaLevelBands bands) {
        List<BandHint> out = new ArrayList<>(GachaTicketItems.Rarity.values().length);
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            out.add(toBandHint(bands, rarity));
        }
        return List.copyOf(out);
    }

    /**
     * B-279 D-1 codex rows: one row per rarity (11, server band + distinct-owned count from the
     * retained history) followed by one won-mark row per configured gokujo prize (4 with the
     * bundled config). {@code won} is proven by the gokujo_wins ledger rows (id or label) or by a
     * gokujo history label in the recent entries. Capped at the wire maximum of 64.
     */
    static List<CodexEntry> buildCodexEntries(
            GachaLevelBands bands,
            Map<String, Integer> ownedByRarity,
            List<GokujoPrizePool.Prize> gokujoPrizes,
            Set<String> wonPrizeIds,
            Set<String> wonPrizeLabels,
            List<HistoryEntry> recentHistory) {
        Map<String, Integer> owned = ownedByRarity == null ? Map.of() : ownedByRarity;
        Set<String> wonIds = wonPrizeIds == null ? Set.of() : wonPrizeIds;
        Set<String> wonLabels = new HashSet<>(wonPrizeLabels == null ? Set.of() : wonPrizeLabels);
        if (recentHistory != null) {
            for (HistoryEntry entry : recentHistory) {
                if (entry != null && entry.gokujoPrizeName() != null && !entry.gokujoPrizeName().isBlank()) {
                    wonLabels.add(entry.gokujoPrizeName());
                }
            }
        }
        List<CodexEntry> out = new ArrayList<>();
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            BandHint hint = toBandHint(bands, rarity);
            out.add(
                    new CodexEntry(
                            rarity.name(),
                            GachaPullService.stripLegacyFormatting(rarity.rarityLabel()),
                            hint.mainMin(),
                            hint.mainMax(),
                            hint.upsideMin(),
                            hint.upsideMax(),
                            Math.max(0, owned.getOrDefault(rarity.name(), 0)),
                            "",
                            false));
        }
        if (gokujoPrizes != null) {
            for (GokujoPrizePool.Prize prize : gokujoPrizes) {
                if (prize == null || out.size() >= 64) {
                    continue;
                }
                boolean won =
                        (prize.id() != null && wonIds.contains(prize.id()))
                                || (prize.label() != null && wonLabels.contains(prize.label()));
                out.add(
                        new CodexEntry(
                                GachaTicketItems.Rarity.GOKUJO.name(),
                                prize.label(),
                                0,
                                0,
                                0,
                                0,
                                0,
                                prize.id(),
                                won));
            }
        }
        return List.copyOf(out);
    }

    public static int rarityColorRgb(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return 0xFFFFFF;
        }
        return switch (rarity) {
            case DIRT -> 0x8B7355;
            case POTETO -> 0xE8C84A;
            case COMMON -> 0xB8C0CC;
            case UNCOMMON -> 0x55FF55;
            case RARE -> 0x55FFFF;
            case EPIC -> 0xE066FF;
            case ULTIMATE -> 0xAA44FF;
            case LEGENDARY -> 0xFFAA00;
            case GODLIKE -> 0x00D4D4;
            case MORIMORI -> 0x32CD32;
            case GOKUJO -> 0xFF4455;
        };
    }
}
