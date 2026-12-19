package dev.fugu.auction;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * One listing at a time. Bids escrow the full amount as a net hold plus a tax hold.
 * Settle releases the tax hold, splits that tax (treasury hold+capture, burn via sink), then captures
 * the net to the seller.
 */
final class AuctionService {
    private final JavaPlugin plugin;
    private final AuctionEconomy economy;
    private final AuctionStore store;
    private final AuctionPendingStore pending;
    private final Logger logger;
    private final BooleanSupplier enabledCheck;
    private final Executor mainExecutor;
    private final Executor asyncExecutor;
    private final int scale;
    private final int taxPercent;
    private final long announceMs;
    private final long bidMs;
    private final long extendWithinMs;
    private final long extendByMs;
    private final long debounceMs;
    private final long maxMinor;
    private final int maxExtensions;

    private static final long HIGH_GAP_MS = 3_000L;

    private volatile AuctionLot lot;
    private boolean busy;
    private boolean recovered;
    private boolean brokenFile;
    private volatile String placeCode = "broke";
    private final ArrayDeque<Attempt> queue = new ArrayDeque<>();
    private volatile Snapshot snap = Snapshot.idle();
    private final Set<UUID> outsiderHints = ConcurrentHashMap.newKeySet();
    private UUID snapLotId;
    private UUID bannedAbortLotId;
    private int bannedAbortAttempts;
    private BossBar bar;
    private final Set<UUID> barViewers = new HashSet<>();
    private long bidStartedAtMs;
    private long lastRemainMs;
    private boolean sentMinute;
    private boolean sentTen;
    private long lastHighAtMs;
    private int highTaskId = -1;
    private PendingHigh pendingHigh;

    private record Attempt(UUID playerId, String name, long minor, long nowMs) {}

    private static final class PendingHigh {
        private String name;
        private long minor;
        private boolean extended;
    }

    enum ChatTake {
        PASS,
        HINT,
        TAKE
    }

    record Snapshot(boolean bidding, UUID seller, Set<UUID> participants) {
        static Snapshot idle() {
            return new Snapshot(false, null, Set.of());
        }
    }

    AuctionService(
            JavaPlugin plugin,
            AuctionEconomy economy,
            AuctionStore store,
            AuctionPendingStore pending,
            int scale,
            int taxPercent,
            long announceMs,
            long bidMs,
            long extendWithinMs,
            long extendByMs,
            long debounceMs,
            long maxMinor) {
        this(
                plugin,
                economy,
                store,
                pending,
                scale,
                taxPercent,
                announceMs,
                bidMs,
                extendWithinMs,
                extendByMs,
                debounceMs,
                maxMinor,
                AuctionLogic.DEFAULT_MAX_EXTENSIONS);
    }

    AuctionService(
            JavaPlugin plugin,
            AuctionEconomy economy,
            AuctionStore store,
            AuctionPendingStore pending,
            int scale,
            int taxPercent,
            long announceMs,
            long bidMs,
            long extendWithinMs,
            long extendByMs,
            long debounceMs,
            long maxMinor,
            int maxExtensions) {
        this(
                plugin,
                economy,
                store,
                pending,
                scale,
                taxPercent,
                announceMs,
                bidMs,
                extendWithinMs,
                extendByMs,
                debounceMs,
                maxMinor,
                maxExtensions,
                plugin.getLogger(),
                plugin::isEnabled,
                task -> plugin.getServer().getScheduler().runTask(plugin, task),
                task -> plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task));
    }

    AuctionService(
            JavaPlugin plugin,
            AuctionEconomy economy,
            AuctionStore store,
            AuctionPendingStore pending,
            int scale,
            int taxPercent,
            long announceMs,
            long bidMs,
            long extendWithinMs,
            long extendByMs,
            long debounceMs,
            long maxMinor,
            Logger logger,
            BooleanSupplier enabledCheck,
            Executor mainExecutor,
            Executor asyncExecutor) {
        this(
                plugin,
                economy,
                store,
                pending,
                scale,
                taxPercent,
                announceMs,
                bidMs,
                extendWithinMs,
                extendByMs,
                debounceMs,
                maxMinor,
                AuctionLogic.DEFAULT_MAX_EXTENSIONS,
                logger,
                enabledCheck,
                mainExecutor,
                asyncExecutor);
    }

    AuctionService(
            JavaPlugin plugin,
            AuctionEconomy economy,
            AuctionStore store,
            AuctionPendingStore pending,
            int scale,
            int taxPercent,
            long announceMs,
            long bidMs,
            long extendWithinMs,
            long extendByMs,
            long debounceMs,
            long maxMinor,
            int maxExtensions,
            Logger logger,
            BooleanSupplier enabledCheck,
            Executor mainExecutor,
            Executor asyncExecutor) {
        this.plugin = plugin;
        this.economy = economy;
        this.store = store;
        this.pending = pending;
        this.logger = logger;
        this.enabledCheck = enabledCheck;
        this.mainExecutor = mainExecutor;
        this.asyncExecutor = asyncExecutor;
        this.scale = scale;
        this.taxPercent = TaxSplit.clampPercent(taxPercent);
        this.announceMs = announceMs;
        this.bidMs = bidMs;
        this.extendWithinMs = extendWithinMs;
        this.extendByMs = extendByMs;
        this.debounceMs = debounceMs;
        this.maxMinor = maxMinor;
        this.maxExtensions = maxExtensions < 0 ? AuctionLogic.DEFAULT_MAX_EXTENSIONS : maxExtensions;
    }

    Snapshot snapshot() {
        return snap;
    }

    boolean isLiveActive() {
        AuctionLot current = lot;
        return current != null
                && (current.phase == AuctionLot.Phase.ANNOUNCE
                        || current.phase == AuctionLot.Phase.BIDDING
                        || current.phase == AuctionLot.Phase.SETTLING);
    }

    String liveSummary() {
        AuctionLot current = lot;
        if (current == null) {
            return "";
        }
        String clock = remainClock();
        String label = current.itemLabel == null || current.itemLabel.isBlank() ? "アイテム" : current.itemLabel;
        return switch (current.phase) {
            case ANNOUNCE -> "告知中: " + label + " (開始まで " + clock + ")";
            case BIDDING -> {
                String high = highCoins();
                yield "入札中: "
                        + label
                        + " | 最高 "
                        + (high == null ? "なし" : high)
                        + " (残り "
                        + clock
                        + ")";
            }
            case SETTLING -> "精算中: " + label;
            default -> "";
        };
    }

    void shutdown() {
        cancelHighTask();
        clearBar();
    }

    ChatTake inspectChat(UUID playerId, String text) {
        Snapshot current = snap;
        if (!current.bidding() || playerId == null) {
            return ChatTake.PASS;
        }
        AuctionLogic.ChatKind kind = AuctionLogic.classifyChat(text);
        if (kind == AuctionLogic.ChatKind.PLAIN) {
            return ChatTake.PASS;
        }
        boolean seller = playerId.equals(current.seller());
        boolean participant = current.participants().contains(playerId);
        if (seller || participant) {
            return ChatTake.TAKE;
        }
        return ChatTake.HINT;
    }

    boolean claimOutsiderHint(UUID playerId) {
        return playerId != null && outsiderHints.add(playerId);
    }

    void tellOutsiderHint(UUID playerId) {
        if (lot == null || lot.phase != AuctionLot.Phase.BIDDING) {
            return;
        }
        tell(playerId, AuctionTexts.outsider());
    }

    void acceptChatBid(UUID playerId, String name, String text) {
        Player live = Bukkit.getServer() == null ? null : Bukkit.getPlayer(playerId);
        if (live != null && live.isDead()) {
            tell(live, AuctionTexts.deadAction());
            return;
        }
        if (lot == null || lot.phase != AuctionLot.Phase.BIDDING) {
            tell(playerId, AuctionTexts.biddingOver());
            return;
        }
        if (lot.seller(playerId)) {
            tell(playerId, AuctionTexts.sellerBid());
            return;
        }
        if (!lot.participant(playerId)) {
            return;
        }
        if (AuctionLogic.classifyChat(text) != AuctionLogic.ChatKind.BID) {
            tell(playerId, AuctionTexts.badFormat());
            return;
        }
        handleBid(playerId, name, text);
    }

    void tick() {
        if (!recovered) {
            recover();
            return;
        }
        if (lot == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (lot.phase == AuctionLot.Phase.BIDDING && now < lot.bidEndsAtMs) {
            noteClock(now);
        }
        if (busy) {
            return;
        }
        try {
            if (lot.phase == AuctionLot.Phase.CANCELLED) {
                Optional<ControlContext> ctx = economy.activeContext();
                if (ctx.isPresent()) {
                    bootCancel(ctx.get());
                }
            } else if (lot.phase == AuctionLot.Phase.ANNOUNCE && now >= lot.announceEndsAtMs) {
                startBidding(now);
            } else if (lot.phase == AuctionLot.Phase.BIDDING && now >= lot.bidEndsAtMs) {
                beginSettle();
            } else if (lot.phase == AuctionLot.Phase.SETTLING) {
                beginSettle();
            }
        } catch (RuntimeException ex) {
            logger.warning("auction tick failed");
        }
    }

    void sell(Player player, String amountText) {
        if (player == null) {
            return;
        }
        if (player.isDead()) {
            tell(player, AuctionTexts.deadAction());
            return;
        }
        String block =
                AuctionLogic.sellBlockReason(
                        recovered, brokenFile, busy, lot == null ? null : lot.phase);
        if (block != null) {
            switch (block) {
                case "recovering" -> tell(player, AuctionTexts.recovering());
                case "broken" -> tell(player, AuctionTexts.brokenStore());
                case "busy" -> tell(player, AuctionTexts.busy());
                case "cancelling" -> tell(player, AuctionTexts.cancelling());
                default -> tell(player, AuctionTexts.inProgress(itemView(lot.itemBytes), remainClock()));
            }
            return;
        }
        if (AuctionLogic.parseMajor(amountText) == null) {
            tell(player, AuctionTexts.sellNotInteger());
            return;
        }
        Long minor = AuctionLogic.parseBidMinor(amountText, scale, maxMinor);
        if (minor == null) {
            tell(player, AuctionTexts.overMax(AuctionLogic.formatBidCoins(maxMinor, scale)));
            return;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (hand == null || AuctionTexts.isAir(hand.getType()) || hand.getAmount() <= 0) {
            tell(player, AuctionTexts.noItem());
            return;
        }
        // Same common guard as AuctionHouseService.postListing (bags/containers, binding curse,
        // blocked PDC incl. boss residue) so live listings cannot bypass item bans.
        // B-257: fail-closed when the item state cannot be judged at all.
        String reject = AuctionHouseItemInspector.rejectListingFailClosed(hand);
        if (reject != null) {
            tell(player, reject);
            return;
        }
        Optional<ControlContext> ctx = economy.activeContext();
        if (ctx.isEmpty()) {
            tell(player, AuctionTexts.coreDown());
            return;
        }
        ItemStack taken = hand.clone();
        // B-257 final gate: re-run the same ban judgement on the exact snapshot that
        // will be escrowed, before the hand is cleared. On rejection (or undecidable
        // state) nothing is listed and the item simply stays in hand.
        String finalReject = AuctionHouseItemInspector.rejectListingFailClosed(taken);
        if (finalReject != null) {
            tell(player, finalReject);
            return;
        }
        byte[] takenBytes;
        try {
            takenBytes = taken.serializeAsBytes();
        } catch (RuntimeException | LinkageError ex) {
            tell(player, AuctionHouseItemInspector.UNDECIDABLE_REASON);
            return;
        }
        player.getInventory().setItemInMainHand(null);
        AuctionLot created = new AuctionLot();
        created.id = UUID.randomUUID();
        created.sellerId = player.getUniqueId();
        created.sellerName = player.getName();
        created.itemBytes = takenBytes;
        created.itemLabel = taken.getType().name().toLowerCase(java.util.Locale.ROOT) + " x" + taken.getAmount();
        created.minMinor = minor;
        created.phase = AuctionLot.Phase.ANNOUNCE;
        created.announceEndsAtMs = System.currentTimeMillis() + announceMs;
        created.controlEpoch = ctx.get().controlEpoch();
        if (!store.save(created)) {
            player.getInventory().addItem(taken);
            tell(player, "出品に失敗しました（保存エラー）");
            return;
        }
        lot = created;
        publish();
        Component shown = AuctionTexts.itemComponent(taken);
        broadcast(AuctionTexts.announced(created.sellerName, shown, AuctionLogic.formatBidCoins(minor, scale)));
        broadcast(AuctionTexts.announceStart(AuctionLogic.formatLead(announceMs)));
    }

    void join(Player player) {
        if (player == null) {
            return;
        }
        if (player.isDead()) {
            tell(player, AuctionTexts.deadAction());
            return;
        }
        if (lot == null) {
            tell(player, AuctionTexts.noListing());
            return;
        }
        if (lot.seller(player.getUniqueId())) {
            tell(player, AuctionTexts.sellerCannotJoin());
            return;
        }
        if (lot.phase != AuctionLot.Phase.ANNOUNCE) {
            if (lot.phase == AuctionLot.Phase.BIDDING) {
                tell(player, AuctionTexts.joinClosed(remainClock()));
            } else {
                tell(player, AuctionTexts.biddingOver());
            }
            return;
        }
        if (!lot.participants.add(player.getUniqueId())) {
            tell(player, AuctionTexts.alreadyJoined());
            return;
        }
        store.save(lot);
        publish();
        tell(player, AuctionTexts.personalJoined());
        broadcast(AuctionTexts.joined(player.getName(), lot.participants.size()));
    }

    void cancel(Player player) {
        if (player == null) {
            return;
        }
        if (player.isDead()) {
            tell(player, AuctionTexts.deadAction());
            return;
        }
        if (lot == null || !lot.seller(player.getUniqueId())) {
            tell(player, AuctionTexts.cannotCancel());
            return;
        }
        if (lot.phase != AuctionLot.Phase.ANNOUNCE) {
            tell(player, AuctionTexts.cancelClosed());
            return;
        }
        if (busy) {
            tell(player, AuctionTexts.busy());
            return;
        }
        byte[] item = lot.itemBytes;
        UUID seller = lot.sellerId;
        UUID lotId = lot.id;
        String sellerName = lot.sellerName;
        if (!give(seller, item, false)) {
            tell(player, AuctionTexts.itemNotReturned());
            return;
        }
        logger.info("auction return lot=" + lotId + " reason=cancel");
        resetHighAnnounce();
        clearBar();
        store.clear();
        lot = null;
        publish();
        broadcast(AuctionTexts.cancelled(sellerName));
    }

    void status(Player player) {
        if (lot == null) {
            tell(player, AuctionTexts.idleStatus());
            return;
        }
        Component item = itemView(lot.itemBytes);
        String min = AuctionLogic.formatGroupedNumber(lot.minMinor, scale);
        String clock = remainClock();
        Component line =
                switch (lot.phase) {
                    case ANNOUNCE -> AuctionTexts.statusAnnounce(item, min, clock);
                    case BIDDING -> AuctionTexts.statusBidding(item, min, highCoins(), highName(), clock);
                    case SETTLING -> AuctionTexts.statusSettling(item);
                    default -> AuctionTexts.idleStatus();
                };
        tell(player, line);
    }

    void info(Player player) {
        if (player == null) {
            return;
        }
        if (lot == null) {
            tell(player, AuctionTexts.idleStatus());
            return;
        }
        status(player);
        ItemStack decoded = decodeItem(lot.itemBytes);
        if (decoded != null) {
            for (Component detail : AuctionTexts.itemInfoLines(decoded)) {
                tell(player, detail);
            }
        }
    }

    void handleBid(UUID playerId, String name, String text) {
        Long minor = AuctionLogic.parseBidMinor(text, scale, maxMinor);
        if (minor == null) {
            tell(playerId, AuctionTexts.overMax(AuctionLogic.formatBidCoins(maxMinor, scale)));
            return;
        }
        queue.add(new Attempt(playerId, name, minor, System.currentTimeMillis()));
        pump();
    }

    void onQuit(Player player) {
        barViewers.remove(player.getUniqueId());
        if (lot != null) {
            lot.noteLogout(player.getUniqueId());
        }
    }

    void onJoin(Player player) {
        if (player == null) {
            return;
        }
        if (!player.isDead()) {
            int delivered = pending.deliver(player);
            if (delivered > 0) {
                tell(player, AuctionTexts.claimed(delivered));
            }
        }
        if (lot != null && lot.phase == AuctionLot.Phase.BIDDING) {
            showBar(player);
            if (lot.participant(player.getUniqueId())) {
                tell(player, AuctionTexts.stillBidding());
            }
        }
    }

    void onRespawn(Player player) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        main(
                () -> {
                    Player online =
                            Bukkit.getServer() == null ? null : Bukkit.getPlayer(playerId);
                    if (online == null || !online.isOnline() || online.isDead()) {
                        return false;
                    }
                    int delivered = pending.deliver(online);
                    if (delivered > 0) {
                        tell(online, AuctionTexts.claimed(delivered));
                    }
                    return true;
                });
    }

    private void recover() {
        if (lot == null && !store.filePresent()) {
            recovered = true;
            publish();
            return;
        }
        if (lot == null) {
            lot = store.load();
            if (lot == null) {
                brokenFile = store.filePresent();
                recovered = true;
                if (brokenFile) {
                    logger.warning("auction lot left unread");
                }
                return;
            }
        }
        Optional<ControlContext> ctx = economy.activeContext();
        if (ctx.isEmpty()) {
            logger.warning("auction recover deferred core inactive");
            return;
        }
        long now = System.currentTimeMillis();
        boolean hasHold = lot.standing != null && lot.standing.hasNetHold();
        AuctionLogic.RestartDecision decision =
                AuctionLogic.decideRestart(
                        lot.phase,
                        now,
                        lot.bidEndsAtMs,
                        hasHold,
                        lot.captureDone,
                        lot.sinkDone,
                        lot.controlEpoch,
                        true,
                        ctx.get().controlEpoch());
        recovered = true;
        publish();
        if (decision == AuctionLogic.RestartDecision.CANCEL) {
            bootCancel(ctx.get());
        } else if (decision == AuctionLogic.RestartDecision.SETTLE) {
            beginSettle();
        }
    }

    /**
     * B-257: re-runs the existing listing ban judgement on the escrowed item bytes.
     * Undecodable bytes or a judgement failure fail closed with
     * {@link AuctionHouseItemInspector#UNDECIDABLE_REASON}; {@code null} means allowed.
     */
    private String escrowBanReason() {
        AuctionLot current = lot;
        if (current == null || current.itemBytes == null || current.itemBytes.length == 0) {
            return AuctionHouseItemInspector.UNDECIDABLE_REASON;
        }
        try {
            ItemStack decoded = decodeItem(current.itemBytes);
            if (decoded == null) {
                return AuctionHouseItemInspector.UNDECIDABLE_REASON;
            }
            return AuctionHouseItemInspector.rejectListingFailClosed(decoded);
        } catch (RuntimeException | LinkageError ex) {
            return AuctionHouseItemInspector.UNDECIDABLE_REASON;
        }
    }

    /**
     * B-257: the escrowed item became banned/undecidable before bidding started, so
     * bidding never opens and the item returns to the seller exactly once. The
     * {@code itemDelivered} flag plus clearing the lot guard against a second return;
     * if the return itself cannot be persisted the lot stays for the next tick retry.
     */
    private void abortBannedBeforeBidding(String reason) {
        AuctionLot current = lot;
        if (current == null || current.itemDelivered) {
            return;
        }
        UUID sellerId = current.sellerId;
        UUID lotId = current.id;
        byte[] item = current.itemBytes;
        String sellerName = current.sellerName == null ? "" : current.sellerName;
        tell(sellerId, reason + "（出品できませんでした）");
        boolean returned;
        try {
            returned = give(sellerId, item, false);
        } catch (RuntimeException | LinkageError ex) {
            returned = false;
        }
        if (!returned) {
            // The lot is preserved for the next tick retry (clearing it here would
            // lose the escrowed item). Warn once per lot to avoid tick-rate spam.
            if (!lotId.equals(bannedAbortLotId)) {
                bannedAbortLotId = lotId;
                bannedAbortAttempts = 0;
            }
            if (++bannedAbortAttempts == 1) {
                logger.warning("auction banned-item return deferred lot=" + lotId);
            }
            return;
        }
        bannedAbortLotId = null;
        bannedAbortAttempts = 0;
        current.itemDelivered = true;
        store.save(current);
        logger.info("auction return lot=" + lotId + " reason=banned-before-bidding");
        resetHighAnnounce();
        clearBar();
        store.clear();
        lot = null;
        publish();
        broadcast(AuctionTexts.cancelled(sellerName));
    }

    private void startBidding(long now) {
        // B-257 final gate: the item state may have changed since sell(); never open
        // bidding for a banned or undecidable escrowed item.
        String ban = escrowBanReason();
        if (ban != null) {
            abortBannedBeforeBidding(ban);
            return;
        }
        lot.phase = AuctionLot.Phase.BIDDING;
        lot.bidEndsAtMs = now + bidMs;
        bidStartedAtMs = now;
        sentMinute = false;
        sentTen = false;
        lastRemainMs = bidMs;
        lastHighAtMs = 0L;
        store.save(lot);
        publish();
        broadcast(AuctionTexts.biddingStarted(AuctionLogic.formatClock(bidMs)));
        noteClock(now);
        logger.info("auction bidding lot=" + lot.id);
    }

    private void pump() {
        if (busy) {
            return;
        }
        Attempt next = queue.poll();
        if (next == null) {
            return;
        }
        if (Bukkit.getServer() != null) {
            Player live = Bukkit.getPlayer(next.playerId);
            if (live != null && live.isDead()) {
                tell(live, AuctionTexts.deadAction());
                pump();
                return;
            }
        }
        if (lot == null || lot.phase != AuctionLot.Phase.BIDDING || next.nowMs >= lot.bidEndsAtMs) {
            tell(next.playerId, AuctionTexts.biddingOver());
            pump();
            return;
        }
        String code =
                AuctionLogic.rejectBid(
                        lot.seller(next.playerId),
                        lot.participant(next.playerId),
                        true,
                        next.minor,
                        lot.minMinor,
                        lot.currentHighMinor(),
                        lot.lastAccepted(next.playerId),
                        next.nowMs,
                        debounceMs);
        if (code != null) {
            if (!"debounce".equals(code)) {
                lot.lastAcceptedAtMs.put(next.playerId, next.nowMs);
            }
            logger.info("auction bid reject code=" + code + " player=" + next.name);
            tell(next.playerId, rejectText(code));
            pump();
            return;
        }
        lot.lastAcceptedAtMs.put(next.playerId, next.nowMs);
        busy = true;
        place(next)
                .whenComplete(
                        (ok, err) ->
                                main(
                                        () -> {
                                            busy = false;
                                            if (err != null || !Boolean.TRUE.equals(ok)) {
                                                tellPlaceFailure(next.playerId);
                                            }
                                            tick();
                                            pump();
                                            return true;
                                        }));
    }

    private CompletableFuture<Boolean> place(Attempt next) {
        Optional<ControlContext> ctxOpt = economy.activeContext();
        if (ctxOpt.isEmpty() || economy.currency().isEmpty() || lot == null) {
            placeCode = "core";
            return CompletableFuture.completedFuture(false);
        }
        ControlContext ctx = ctxOpt.get();
        UUID lotId = lot.id;
        UUID sellerId = lot.sellerId;
        long tax = AuctionLogic.taxMinor(next.minor, taxPercent);
        long net = next.minor - tax;
        if (net <= 0) {
            placeCode = "bad";
            return CompletableFuture.completedFuture(false);
        }
        AuctionLot.Hold prev = lot.standing;
        boolean same = prev != null && next.playerId.equals(prev.playerId);
        if (same) {
            long neededExtra = Math.max(0L, next.minor - prev.amountMinor);
            return async(() -> economy.balanceMinor(next.playerId, ctx), Optional.<Long>empty())
                    .thenCompose(
                            balanceOpt -> {
                                if (balanceOpt.isPresent() && balanceOpt.get() < neededExtra) {
                                    placeCode = "broke";
                                    return CompletableFuture.completedFuture(false);
                                }
                                int[] seqBox = new int[1];
                                return main(
                                                () -> {
                                                    if (lot == null
                                                            || !lot.id.equals(lotId)
                                                            || lot.phase != AuctionLot.Phase.BIDDING
                                                            || lot.standing != prev) {
                                                        return false;
                                                    }
                                                    seqBox[0] = lot.nextSeq++;
                                                    lot.standing = null;
                                                    store.save(lot);
                                                    publish();
                                                    return true;
                                                })
                                        .thenCompose(
                                                prepared -> {
                                                    if (!prepared) {
                                                        placeCode = "bad";
                                                        return CompletableFuture.completedFuture(false);
                                                    }
                                                    int seq = seqBox[0];
                                                    return releaseHold(lotId, prev, ctx)
                                                            .thenCompose(
                                                                    released -> {
                                                                        if (!released) {
                                                                            placeCode = "release";
                                                                            return main(
                                                                                    () -> {
                                                                                        if (lot != null
                                                                                                && lot.id.equals(lotId)) {
                                                                                            lot.standing = prev;
                                                                                            store.save(lot);
                                                                                            publish();
                                                                                        }
                                                                                        return false;
                                                                                    });
                                                                        }
                                                                        return holdNew(lotId, sellerId, seq, next, net, tax, false, ctx)
                                                                                .thenCompose(
                                                                                        held -> {
                                                                                            if (held == null) {
                                                                                                placeCode = "broke";
                                                                                                return rehold(lotId, sellerId, prev, ctx)
                                                                                                        .thenCompose(
                                                                                                                restored ->
                                                                                                                        main(
                                                                                                                                () -> {
                                                                                                                                    if (lot != null
                                                                                                                                            && lot.id.equals(
                                                                                                                                                    lotId)) {
                                                                                                                                        lot.standing = restored;
                                                                                                                                        store.save(lot);
                                                                                                                                        publish();
                                                                                                                                    }
                                                                                                                                    return false;
                                                                                                                                }));
                                                                                            }
                                                                                            return commit(lotId, held, next.nowMs, null, ctx);
                                                                                        });
                                                                    });
                                                });
                            });
        }
        int seq = lot.nextSeq++;
        store.save(lot);
        return holdNew(lotId, sellerId, seq, next, net, tax, false, ctx)
                .thenCompose(
                        held -> {
                            if (held == null) {
                                placeCode = "broke";
                                return CompletableFuture.completedFuture(false);
                            }
                            return commit(lotId, held, next.nowMs, prev, ctx);
                        });
    }

    private CompletableFuture<Boolean> commit(
            UUID lotId, AuctionLot.Hold held, long nowMs, AuctionLot.Hold releaseAfter, ControlContext ctx) {
        return main(
                        () -> {
                            if (lot == null || !lot.id.equals(lotId) || lot.phase != AuctionLot.Phase.BIDDING) {
                                return false;
                            }
                            if (nowMs >= lot.bidEndsAtMs) {
                                return false;
                            }
                            if (releaseAfter != null) {
                                lot.stale.add(releaseAfter);
                            }
                            lot.standing = held;
                            long updated =
                                    AuctionLogic.applyExtension(
                                            lot.bidEndsAtMs,
                                            nowMs,
                                            extendWithinMs,
                                            extendByMs,
                                            lot.extensionCount,
                                            maxExtensions);
                            boolean extended = updated != lot.bidEndsAtMs;
                            if (extended) {
                                lot.extensionCount++;
                            }
                            lot.bidEndsAtMs = updated;
                            store.save(lot);
                            publish();
                            queueHigh(held.playerName, held.amountMinor, extended);
                            logger
                                    .info(
                                            "auction bid lot="
                                                    + lotId
                                                    + " player="
                                                    + held.playerName
                                                    + " minor="
                                                    + held.amountMinor);
                            return true;
                        })
                .thenCompose(
                        committed -> {
                            if (!committed) {
                                return releaseHold(lotId, held, ctx).thenApply(ignored -> false);
                            }
                            if (releaseAfter == null) {
                                return CompletableFuture.completedFuture(true);
                            }
                            return releaseHold(lotId, releaseAfter, ctx)
                                    .thenCompose(
                                            ok ->
                                                    main(
                                                            () -> {
                                                                if (lot != null && lot.id.equals(lotId) && ok) {
                                                                    lot.stale.remove(releaseAfter);
                                                                    store.save(lot);
                                                                }
                                                                if (ok && releaseAfter.playerId != null) {
                                                                    tell(
                                                                            releaseAfter.playerId,
                                                                            AuctionTexts.outbid(
                                                                                    held.playerName,
                                                                                    AuctionLogic.formatBidCoins(
                                                                                            releaseAfter.amountMinor,
                                                                                            scale)));
                                                                }
                                                                if (!ok) {
                                                                    logger
                                                                            .warning(
                                                                                    "auction release previous failed seq="
                                                                                            + releaseAfter.seq);
                                                                }
                                                                return true;
                                                            }));
                        });
    }

    private CompletableFuture<AuctionLot.Hold> holdNew(
            UUID lotId,
            UUID sellerId,
            int seq,
            Attempt next,
            long net,
            long tax,
            boolean rehold,
            ControlContext ctx) {
        String netStep = (rehold ? "rehold-net-" : "hold-net-") + seq;
        String taxStep = (rehold ? "rehold-tax-" : "hold-tax-") + seq;
        return economy
                .hold(lotId, netStep, next.playerId, sellerId, net, ctx)
                .thenCompose(
                        netRes -> {
                            if (!AuctionEconomy.okHold(netRes)) {
                                return CompletableFuture.completedFuture(null);
                            }
                            String netId = netRes.operationId().orElseThrow().value();
                            if (tax <= 0) {
                                return CompletableFuture.completedFuture(holdOf(seq, next, net, tax, netId, null, rehold));
                            }
                            return economy
                                    .hold(lotId, taxStep, next.playerId, sellerId, tax, ctx)
                                    .thenCompose(
                                            taxRes -> {
                                                if (!AuctionEconomy.okHold(taxRes)) {
                                                    String abort = (rehold ? "abort-rehold-net-" : "abort-net-") + seq;
                                                    return economy
                                                            .release(lotId, abort, netId, ctx)
                                                            .thenApply(ignored -> null);
                                                }
                                                return CompletableFuture.completedFuture(
                                                        holdOf(
                                                                seq,
                                                                next,
                                                                net,
                                                                tax,
                                                                netId,
                                                                taxRes.operationId().orElseThrow().value(),
                                                                rehold));
                                            });
                        });
    }

    private CompletableFuture<AuctionLot.Hold> rehold(
            UUID lotId, UUID sellerId, AuctionLot.Hold old, ControlContext ctx) {
        if (old == null || old.playerId == null) {
            return CompletableFuture.completedFuture(null);
        }
        int[] seqBox = new int[1];
        return main(
                        () -> {
                            if (lot == null || !lot.id.equals(lotId)) {
                                return false;
                            }
                            seqBox[0] = lot.nextSeq++;
                            store.save(lot);
                            return true;
                        })
                .thenCompose(
                        ok -> {
                            if (!ok) {
                                return CompletableFuture.completedFuture(null);
                            }
                            Attempt again =
                                    new Attempt(old.playerId, old.playerName, old.amountMinor, old.atMs);
                            return holdNew(
                                    lotId,
                                    sellerId,
                                    seqBox[0],
                                    again,
                                    old.netMinor,
                                    old.taxMinor,
                                    true,
                                    ctx);
                        });
    }

    private static AuctionLot.Hold holdOf(
            int seq, Attempt next, long net, long tax, String netId, String taxId, boolean rehold) {
        AuctionLot.Hold hold = new AuctionLot.Hold();
        hold.seq = seq;
        hold.playerId = next.playerId;
        hold.playerName = next.name;
        hold.amountMinor = next.minor;
        hold.taxMinor = tax;
        hold.netMinor = net;
        hold.netHoldId = netId;
        hold.taxHoldId = taxId;
        hold.atMs = next.nowMs;
        hold.rehold = rehold;
        return hold;
    }

    private CompletableFuture<Boolean> releaseHold(UUID lotId, AuctionLot.Hold hold, ControlContext ctx) {
        if (hold == null) {
            return CompletableFuture.completedFuture(true);
        }
        CompletableFuture<Boolean> chain = CompletableFuture.completedFuture(true);
        if (hold.taxHoldId != null && !hold.taxHoldId.isBlank()) {
            chain =
                    economy.release(lotId, hold.taxReleaseStep(), hold.taxHoldId, ctx)
                            .thenApply(AuctionEconomy::ok);
        }
        return chain.thenCompose(
                taxOk -> {
                    if (!hold.hasNetHold()) {
                        return CompletableFuture.completedFuture(taxOk);
                    }
                    return economy
                            .release(lotId, hold.netReleaseStep(), hold.netHoldId, ctx)
                            .thenApply(netRes -> taxOk && AuctionEconomy.ok(netRes));
                });
    }

    private void beginSettle() {
        if (lot == null || busy) {
            return;
        }
        if (lot.phase != AuctionLot.Phase.BIDDING && lot.phase != AuctionLot.Phase.SETTLING) {
            return;
        }
        busy = true;
        if (lot.phase == AuctionLot.Phase.BIDDING) {
            lot.phase = AuctionLot.Phase.SETTLING;
            store.save(lot);
            publish();
            resetHighAnnounce();
            clearBar();
        }
        Optional<ControlContext> ctxOpt = economy.activeContext();
        if (ctxOpt.isEmpty()) {
            busy = false;
            logger.warning("auction settle deferred core inactive");
            return;
        }
        ControlContext ctx = ctxOpt.get();
        // B-257 final gate: re-judge the escrowed item immediately before any money
        // capture or winner delivery. A banned/undecidable item is never settled:
        // abortLot releases every hold back to the bidders and returns the item
        // to the seller exactly once (itemDelivered guard + lot clear).
        // P1 guard: once money has actually moved (net captured / tax sunk or
        // released) or the item was already delivered, aborting can no longer
        // release the captured hold and would strand the lot in a permanent
        // CANCELLED retry loop with the buyer charged. Such lots skip the gate
        // and finish the settle normally (settleMoney resumes from the persisted
        // step flags), so neither funds nor the item can be lost or duplicated.
        String ban = escrowBanReason();
        boolean moneyAlreadyMoved =
                lot.captureDone || lot.sinkDone || lot.taxReleased || lot.itemDelivered;
        if (ban != null && !moneyAlreadyMoved) {
            UUID lotId = lot.id;
            tell(lot.sellerId, ban + "（出品できませんでした）");
            logger.warning("auction settle aborted banned item lot=" + lotId);
            busy = false;
            abortLot(ctx, true);
            return;
        }
        if (ban != null) {
            logger.warning(
                    "auction settle completing despite banned item lot="
                            + lot.id
                            + " captureDone="
                            + lot.captureDone
                            + " sinkDone="
                            + lot.sinkDone
                            + " taxReleased="
                            + lot.taxReleased
                            + " itemDelivered="
                            + lot.itemDelivered);
        }
        if (lot.standing == null || !lot.standing.hasNetHold()) {
            finishReturn(lot.sellerId, lot.itemBytes, lot.id, "no-bid");
            return;
        }
        UUID lotId = lot.id;
        AuctionLot.Hold win = lot.standing;
        settleMoney(ctx, lotId, win)
                .whenComplete(
                        (ok, err) ->
                                main(
                                        () -> {
                                            if (lot == null || !lot.id.equals(lotId)) {
                                                busy = false;
                                                pump();
                                                return true;
                                            }
                                            if (err != null || !Boolean.TRUE.equals(ok)) {
                                                logger.warning("auction settle retry lot=" + lotId);
                                                busy = false;
                                                return true;
                                            }
                                            boolean justDelivered = false;
                                            if (!lot.itemDelivered) {
                                                if (!give(win.playerId, lot.itemBytes, true)) {
                                                    busy = false;
                                                    return true;
                                                }
                                                lot.itemDelivered = true;
                                                justDelivered = true;
                                                store.save(lot);
                                            }
                                            if (justDelivered) {
                                                LifeNotes.won(win.playerId, win.playerName);
                                            }
                                            logger
                                                    .info(
                                                            "auction settle lot="
                                                                    + lotId
                                                                    + " capture="
                                                                    + lot.captureOperationId
                                                                    + " sink="
                                                                    + lot.sinkOperationId
                                                                    + " taxMinor="
                                                                    + win.taxMinor
                                                                    + " netMinor="
                                                                    + win.netMinor
                                                                    + " treasuryMinor="
                                                                    + lot.settledTreasuryMinor
                                                                    + " burnMinor="
                                                                    + lot.settledBurnMinor
                                                                    + " treasuryFallback="
                                                                    + lot.settledTreasuryFallback);
                                            broadcast(
                                                    AuctionTexts.won(
                                                            win.playerName,
                                                            itemView(lot.itemBytes),
                                                            AuctionLogic.formatBidCoins(win.amountMinor, scale)));
                                            broadcast(
                                                    AuctionTexts.tax(
                                                            AuctionLogic.formatExactNumber(win.taxMinor, scale),
                                                            taxPercent,
                                                            lot.sellerName,
                                                            AuctionLogic.formatSettleCoins(win.netMinor, scale)));
                                            store.clear();
                                            lot = null;
                                            publish();
                                            busy = false;
                                            pump();
                                            return true;
                                        }));
    }

    private CompletableFuture<Boolean> settleMoney(ControlContext ctx, UUID lotId, AuctionLot.Hold win) {
        Set<UUID> sweepBuyers = collectSweepBuyers(lot);
        boolean alreadyCaptured = lot.captureDone;
        boolean alreadyTaxReleased = lot.taxReleased;
        boolean alreadySunk = lot.sinkDone;
        CompletableFuture<Boolean> captured;
        if (alreadyCaptured) {
            captured = CompletableFuture.completedFuture(true);
        } else if (!win.hasNetHold()) {
            captured = CompletableFuture.completedFuture(false);
        } else {
            captured =
                    economy.capture(lotId, "capture", win.netHoldId, ctx)
                            .thenCompose(
                                    cap ->
                                            main(
                                                    () -> {
                                                        if (!AuctionEconomy.ok(cap)
                                                                || lot == null
                                                                || !lot.id.equals(lotId)) {
                                                            return false;
                                                        }
                                                        lot.captureDone = true;
                                                        lot.captureOperationId =
                                                                cap.operationId()
                                                                        .orElseThrow()
                                                                        .value();
                                                        store.save(lot);
                                                        return true;
                                                    }));
        }
        CompletableFuture<Boolean> sunk =
                captured.thenCompose(
                        capOk -> {
                            if (!Boolean.TRUE.equals(capOk)) {
                                return CompletableFuture.completedFuture(false);
                            }
                            if (alreadySunk) {
                                return CompletableFuture.completedFuture(true);
                            }
                            if (win.taxMinor <= 0) {
                                return main(
                                        () -> {
                                            if (lot == null || !lot.id.equals(lotId)) {
                                                return false;
                                            }
                                            lot.taxReleased = true;
                                            lot.sinkDone = true;
                                            lot.sinkOperationId = "none";
                                            store.save(lot);
                                            return true;
                                        });
                            }
                            if (!alreadyTaxReleased
                                    && (win.taxHoldId == null || win.taxHoldId.isBlank())) {
                                return CompletableFuture.completedFuture(false);
                            }
                            CompletableFuture<Boolean> released =
                                    alreadyTaxReleased
                                            ? CompletableFuture.completedFuture(true)
                                            : economy.release(
                                                            lotId,
                                                            "settle-release-tax",
                                                            win.taxHoldId,
                                                            ctx)
                                                    .thenCompose(
                                                            rel ->
                                                                    main(
                                                                            () -> {
                                                                                if (!AuctionEconomy.ok(rel)
                                                                                        || lot == null
                                                                                        || !lot.id.equals(
                                                                                                lotId)) {
                                                                                    return false;
                                                                                }
                                                                                lot.taxReleased =
                                                                                        true;
                                                                                store.save(lot);
                                                                                return true;
                                                                            }));
                            return released.thenCompose(
                                    relOk -> {
                                        if (!Boolean.TRUE.equals(relOk)) {
                                            return CompletableFuture.completedFuture(false);
                                        }
                                        return collectTaxAfterRelease(ctx, lotId, win);
                                    });
                        });
        return sunk.thenCompose(
                ok -> {
                    if (!Boolean.TRUE.equals(ok)) {
                        return CompletableFuture.completedFuture(false);
                    }
                    String keepTax =
                            (lot != null && lot.id.equals(lotId) && !lot.taxReleased)
                                    ? win.taxHoldId
                                    : null;
                    return sweep(ctx, lotId, win.netHoldId, keepTax, sweepBuyers);
                });
    }

    private CompletableFuture<Boolean> collectTaxAfterRelease(
            ControlContext ctx, UUID lotId, AuctionLot.Hold win) {
        return economy.collectTax(lotId, win.playerId, win.taxMinor, ctx, taxFallbackMark(lotId))
                .thenCompose(result -> main(() -> applyTaxRoute(lotId, result)));
    }

    private boolean applyTaxRoute(UUID lotId, TaxSplit.RouteResult result) {
        if (result == null || !result.ok() || lot == null || !lot.id.equals(lotId)) {
            return false;
        }
        lot.sinkDone = true;
        if (result.treasuryStuck()) {
            lot.sinkOperationId = "escrow";
        } else if (result.treasuryFellBack()) {
            lot.sinkOperationId = "fallback";
        } else {
            lot.sinkOperationId = "split";
        }
        lot.settledTreasuryMinor = result.treasuryPaid();
        lot.settledBurnMinor = result.burned();
        lot.settledTreasuryFallback = result.treasuryFellBack();
        store.save(lot);
        return true;
    }

    private TaxSplit.FallbackMark taxFallbackMark(UUID lotId) {
        return new TaxSplit.FallbackMark() {
            @Override
            public boolean pending() {
                AuctionLot current = lot;
                return current != null && current.id.equals(lotId) && current.taxFallback;
            }

            @Override
            public void markPending() {
                markPendingAsync().join();
            }

            @Override
            public CompletableFuture<Void> markPendingAsync() {
                return main(
                                () -> {
                                    if (lot != null && lot.id.equals(lotId)) {
                                        lot.taxFallback = true;
                                        store.save(lot);
                                    }
                                    return true;
                                })
                        .thenAccept(ignored -> {});
            }
        };
    }

    private void finishReturn(UUID playerId, byte[] item, UUID lotId, String reason) {
        if (!give(playerId, item, false)) {
            busy = false;
            return;
        }
        String sellerName = lot == null ? "" : lot.sellerName;
        logger.info("auction return lot=" + lotId + " reason=" + reason);
        resetHighAnnounce();
        clearBar();
        broadcast(AuctionTexts.noBid(itemView(item), sellerName));
        store.clear();
        lot = null;
        publish();
        busy = false;
        pump();
    }

    private void bootCancel(ControlContext ctx) {
        abortLot(ctx, false);
    }

    /**
     * Releases every bidder hold and returns the escrowed item to the seller once.
     * Used for restart cancellation and, with {@code bannedAbort}, for the B-257
     * settle gate (correct notification wording instead of the restart text).
     * Callers must only route here while no money has been captured yet.
     */
    private void abortLot(ControlContext ctx, boolean bannedAbort) {
        if (lot == null || busy) {
            return;
        }
        busy = true;
        lot.phase = AuctionLot.Phase.CANCELLED;
        store.save(lot);
        publish();
        resetHighAnnounce();
        clearBar();
        UUID lotId = lot.id;
        UUID seller = lot.sellerId;
        String sellerName = lot.sellerName == null ? "" : lot.sellerName;
        byte[] item = lot.itemBytes.clone();
        Set<UUID> bidders = new LinkedHashSet<>();
        if (lot.standing != null && lot.standing.playerId != null) {
            bidders.add(lot.standing.playerId);
        }
        for (AuctionLot.Hold hold : lot.stale) {
            if (hold.playerId != null) {
                bidders.add(hold.playerId);
            }
        }
        Set<UUID> sweepBuyers = collectSweepBuyers(lot);
        releaseKnown(lotId, ctx)
                .thenCompose(
                        ok -> {
                            if (!Boolean.TRUE.equals(ok)) {
                                return CompletableFuture.completedFuture(false);
                            }
                            return sweep(ctx, lotId, null, null, sweepBuyers);
                        })
                .whenComplete(
                        (ok, err) ->
                                main(
                                        () -> {
                                            if (lot == null || !lot.id.equals(lotId)) {
                                                busy = false;
                                                return true;
                                            }
                                            if (err != null || !Boolean.TRUE.equals(ok)) {
                                                logger.warning("auction restart release retry lot=" + lotId);
                                                busy = false;
                                                return true;
                                            }
                                            if (!lot.itemDelivered) {
                                                if (!give(seller, item, false)) {
                                                    busy = false;
                                                    return true;
                                                }
                                                lot.itemDelivered = true;
                                                store.save(lot);
                                            }
                                            logger.info(
                                                    "auction return lot="
                                                            + lotId
                                                            + " reason="
                                                            + (bannedAbort ? "banned" : "restart"));
                                            if (bannedAbort) {
                                                broadcast(AuctionTexts.cancelled(sellerName));
                                            } else {
                                                broadcast(AuctionTexts.restarted());
                                            }
                                            for (UUID bidder : bidders) {
                                                tell(
                                                        bidder,
                                                        bannedAbort
                                                                ? AuctionTexts.personalCancelled()
                                                                : AuctionTexts.personalRestarted());
                                            }
                                            store.clear();
                                            lot = null;
                                            publish();
                                            busy = false;
                                            return true;
                                        }));
    }

    private CompletableFuture<Boolean> releaseKnown(UUID lotId, ControlContext ctx) {
        List<AuctionLot.Hold> holds = new ArrayList<>();
        if (lot != null && lot.standing != null) {
            holds.add(lot.standing);
        }
        if (lot != null) {
            holds.addAll(lot.stale);
        }
        CompletableFuture<Boolean> chain = CompletableFuture.completedFuture(true);
        for (AuctionLot.Hold hold : holds) {
            chain = chain.thenCompose(ok -> releaseHold(lotId, hold, ctx).thenApply(next -> ok && next));
        }
        return chain;
    }

    private static Set<UUID> collectSweepBuyers(AuctionLot current) {
        Set<UUID> buyers = new LinkedHashSet<>();
        if (current == null) {
            return buyers;
        }
        for (UUID id : current.participants) {
            if (id != null) {
                buyers.add(id);
            }
        }
        if (current.standing != null && current.standing.playerId != null) {
            buyers.add(current.standing.playerId);
        }
        for (AuctionLot.Hold hold : current.stale) {
            if (hold.playerId != null) {
                buyers.add(hold.playerId);
            }
        }
        return buyers;
    }

    private CompletableFuture<Boolean> sweep(
            ControlContext ctx,
            UUID lotId,
            String keepNetHoldId,
            String keepTaxHoldId,
            Set<UUID> buyers) {
        Set<UUID> uniqueBuyers = buyers == null ? Set.of() : new LinkedHashSet<>(buyers);
        if (uniqueBuyers.isEmpty()) {
            return CompletableFuture.completedFuture(true);
        }
        return async(
                        () -> collectOpenHolds(uniqueBuyers, ctx, keepNetHoldId, keepTaxHoldId),
                        Optional.<List<CurrencyService.OpenHold>>empty())
                .thenCompose(
                        openOpt -> {
                            if (openOpt.isEmpty()) {
                                return CompletableFuture.completedFuture(false);
                            }
                            CompletableFuture<Boolean> chain =
                                    CompletableFuture.completedFuture(true);
                            for (CurrencyService.OpenHold hold : openOpt.get()) {
                                String step = "sweep-" + hold.operationId().value();
                                chain =
                                        chain.thenCompose(
                                                ok ->
                                                        economy.release(
                                                                        lotId,
                                                                        step,
                                                                        hold.operationId().value(),
                                                                        ctx)
                                                                .thenApply(
                                                                        res ->
                                                                                ok
                                                                                        && AuctionEconomy
                                                                                                .ok(
                                                                                                        res)));
                            }
                            return chain;
                        });
    }

    private Optional<List<CurrencyService.OpenHold>> collectOpenHolds(
            Set<UUID> buyers, ControlContext ctx, String keepNetHoldId, String keepTaxHoldId) {
        String treasuryStr = economy.treasuryId() == null ? null : economy.treasuryId().toString();
        List<CurrencyService.OpenHold> open = new ArrayList<>();
        for (UUID buyer : buyers) {
            Optional<List<CurrencyService.OpenHold>> holdsOpt = economy.listOpen(buyer, ctx);
            if (holdsOpt.isEmpty()) {
                return Optional.empty();
            }
            for (CurrencyService.OpenHold hold : holdsOpt.get()) {
                String holdOp = hold.operationId() == null ? null : hold.operationId().value();
                String sellerId = hold.sellerId() == null ? null : hold.sellerId().value();
                if (!AuctionLogic.shouldSweepHold(
                        holdOp, hold.reason(), sellerId, keepNetHoldId, keepTaxHoldId, treasuryStr)) {
                    continue;
                }
                open.add(hold);
            }
        }
        return Optional.of(open);
    }

    private boolean give(UUID playerId, byte[] bytes, boolean winnerLine) {
        if (playerId == null || bytes == null || bytes.length == 0) {
            logger.warning("auction missing item");
            return false;
        }
        ItemStack stack;
        try {
            stack = ItemStack.deserializeBytes(bytes);
        } catch (RuntimeException | LinkageError ex) {
            logger.warning("auction item decode failed");
            return false;
        }
        ItemStack shown = stack.clone();
        Player player = Bukkit.getServer() == null ? null : Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline() || player.isDead()) {
            return pending.enqueue(playerId, stack);
        }
        int fit = Math.min(stack.getAmount(), AuctionPendingStore.freeSpaceFor(player.getInventory(), stack));
        if (fit <= 0) {
            if (!pending.enqueue(playerId, stack)) {
                return false;
            }
            tell(player, AuctionTexts.inventoryFull());
            return true;
        }
        if (fit < stack.getAmount()) {
            ItemStack overflow = stack.clone();
            overflow.setAmount(stack.getAmount() - fit);
            // Persist overflow BEFORE adding the partial stack so a save failure never causes partial dupes.
            if (!pending.enqueue(playerId, overflow)) {
                return false;
            }
            ItemStack direct = stack.clone();
            direct.setAmount(fit);
            var leftover = player.getInventory().addItem(direct);
            if (!leftover.isEmpty()) {
                for (ItemStack extra : leftover.values()) {
                    if (!pending.enqueue(playerId, extra)) {
                        logger.severe(
                                "auction partial leftover enqueue failed player=" + playerId);
                    }
                }
            }
            tell(player, AuctionTexts.inventoryFull());
            return true;
        }
        var leftover = player.getInventory().addItem(stack);
        if (!leftover.isEmpty()) {
            for (ItemStack extra : leftover.values()) {
                if (!pending.enqueue(playerId, extra)) {
                    logger.severe("auction unexpected leftover enqueue failed player=" + playerId);
                }
            }
            tell(player, AuctionTexts.inventoryFull());
            return true;
        }
        if (winnerLine) {
            tell(player, AuctionTexts.delivered(AuctionTexts.itemComponent(shown)));
        }
        return true;
    }

    private void publish() {
        UUID id = lot == null ? null : lot.id;
        if ((id == null) != (snapLotId == null) || (id != null && !id.equals(snapLotId))) {
            outsiderHints.clear();
            snapLotId = id;
        }
        if (lot == null) {
            snap = Snapshot.idle();
            return;
        }
        snap = new Snapshot(lot.phase == AuctionLot.Phase.BIDDING, lot.sellerId, Set.copyOf(lot.participants));
    }

    private void broadcast(Component component) {
        if (Bukkit.getServer() != null) {
            Bukkit.broadcast(component);
        }
    }

    private void tell(Player player, Component body) {
        if (player != null && body != null) {
            player.sendMessage(body);
        }
    }

    private void tell(Player player, String body) {
        tell(player, AuctionTexts.personalText(body));
    }

    private void tell(UUID playerId, Component body) {
        if (playerId == null || Bukkit.getServer() == null) {
            return;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player != null) {
            tell(player, body);
        }
    }

    private void tell(UUID playerId, String body) {
        tell(playerId, AuctionTexts.personalText(body));
    }

    private Component rejectText(String code) {
        return switch (code) {
            case "seller" -> AuctionTexts.sellerBid();
            case "debounce" -> AuctionTexts.debounced();
            case "min" -> AuctionTexts.belowMin(AuctionLogic.formatBidCoins(lot.minMinor, scale));
            case "low" -> AuctionTexts.notHigher(AuctionLogic.formatBidCoins(lot.currentHighMinor(), scale));
            case "closed" -> AuctionTexts.biddingOver();
            case "outsider" -> AuctionTexts.outsider();
            default -> AuctionTexts.cannotBid();
        };
    }

    private void tellPlaceFailure(UUID playerId) {
        switch (placeCode) {
            case "core" -> tell(playerId, AuctionTexts.coreDown());
            case "bad" -> tell(playerId, AuctionTexts.cannotBid());
            case "release" -> tell(playerId, AuctionTexts.releasePreviousFailed());
            case "broke" -> tell(playerId, AuctionTexts.broke(balanceCoins(playerId)));
            default -> tell(playerId, AuctionTexts.cannotBid());
        }
    }

    private String balanceCoins(UUID playerId) {
        Optional<Long> balance = economy.balanceMinor(playerId);
        if (balance.isEmpty()) {
            return null;
        }
        long minor = balance.get();
        int digits = Math.max(0, scale);
        long factor = 1L;
        for (int i = 0; i < digits; i++) {
            factor *= 10L;
        }
        if (factor > 0 && minor % factor == 0L) {
            return AuctionLogic.formatBidCoins(minor, scale);
        }
        return AuctionLogic.formatSettleCoins(minor, scale);
    }

    private ItemStack decodeItem(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try {
            return ItemStack.deserializeBytes(bytes);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private Component itemView(byte[] bytes) {
        ItemStack stack = decodeItem(bytes);
        if (stack == null) {
            return AuctionTexts.white("アイテム");
        }
        return AuctionTexts.itemComponent(stack);
    }

    private String remainClock() {
        if (lot == null) {
            return AuctionLogic.formatClock(0L);
        }
        long now = System.currentTimeMillis();
        long end =
                switch (lot.phase) {
                    case ANNOUNCE -> lot.announceEndsAtMs;
                    case BIDDING -> lot.bidEndsAtMs;
                    default -> now;
                };
        return AuctionLogic.formatClock(Math.max(0L, end - now));
    }

    private String highCoins() {
        if (lot == null || lot.currentHighMinor() <= 0L) {
            return null;
        }
        return AuctionLogic.formatBidCoins(lot.currentHighMinor(), scale);
    }

    private String highName() {
        if (lot == null || lot.standing == null) {
            return "";
        }
        return lot.standing.playerName;
    }

    private void noteClock(long now) {
        if (lot == null || lot.phase != AuctionLot.Phase.BIDDING) {
            return;
        }
        long remaining = Math.max(0L, lot.bidEndsAtMs - now);
        if (!sentMinute && lastRemainMs > 60_000L && remaining <= 60_000L && remaining > 0L) {
            sentMinute = true;
            broadcast(AuctionTexts.remain("残り1分", highCoins(), highName()));
        }
        if (!sentTen && lastRemainMs > 10_000L && remaining <= 10_000L && remaining > 0L) {
            sentTen = true;
            broadcast(AuctionTexts.remain("残り10秒", highCoins(), highName()));
        }
        lastRemainMs = remaining;
        syncBar(remaining);
        if (Bukkit.getServer() != null
                && lot.standing != null
                && lot.standing.playerId != null
                && lot.currentHighMinor() > 0L) {
            Player leader = Bukkit.getPlayer(lot.standing.playerId);
            if (leader != null && leader.isOnline()) {
                leader.sendActionBar(
                        AuctionTexts.actionLead(AuctionLogic.formatBidCoins(lot.currentHighMinor(), scale)));
            }
        }
    }

    private void syncBar(long remaining) {
        if (lot == null || lot.phase != AuctionLot.Phase.BIDDING || Bukkit.getServer() == null) {
            return;
        }
        long span = Math.max(1L, lot.bidEndsAtMs - bidStartedAtMs);
        float progress = (float) Math.max(0d, Math.min(1d, remaining / (double) span));
        Component name = AuctionTexts.bossBar(AuctionLogic.formatClock(remaining), highCoins(), highName());
        if (bar == null) {
            bar = BossBar.bossBar(name, progress, BossBar.Color.YELLOW, BossBar.Overlay.PROGRESS);
        } else {
            bar.name(name);
            bar.progress(progress);
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            showBar(player);
        }
    }

    private void showBar(Player player) {
        if (bar == null || player == null || !player.isOnline()) {
            return;
        }
        if (barViewers.add(player.getUniqueId())) {
            player.showBossBar(bar);
        }
    }

    private void clearBar() {
        if (bar == null) {
            barViewers.clear();
            return;
        }
        if (Bukkit.getServer() != null) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.hideBossBar(bar);
            }
        }
        barViewers.clear();
        bar = null;
    }

    private void queueHigh(String name, long minor, boolean extended) {
        PendingHigh next = new PendingHigh();
        next.name = name;
        next.minor = minor;
        next.extended = extended;
        pendingHigh = next;
        flushHigh(System.currentTimeMillis());
    }

    private void flushHigh(long now) {
        if (pendingHigh == null) {
            return;
        }
        if (!AuctionLogic.highAnnounceDue(lastHighAtMs, now, HIGH_GAP_MS)) {
            if (highTaskId >= 0 || plugin == null || !enabledCheck.getAsBoolean()) {
                return;
            }
            long waitMs = HIGH_GAP_MS - (now - lastHighAtMs);
            long ticks = Math.max(1L, (waitMs + 49L) / 50L);
            highTaskId =
                    plugin.getServer()
                            .getScheduler()
                            .runTaskLater(
                                    plugin,
                                    () -> {
                                        highTaskId = -1;
                                        flushHigh(System.currentTimeMillis());
                                    },
                                    ticks)
                            .getTaskId();
            return;
        }
        PendingHigh send = pendingHigh;
        pendingHigh = null;
        lastHighAtMs = now;
        if (lot == null || lot.phase != AuctionLot.Phase.BIDDING) {
            return;
        }
        String clock = AuctionLogic.formatClock(Math.max(0L, lot.bidEndsAtMs - now));
        broadcast(
                AuctionTexts.high(
                        send.name,
                        AuctionLogic.formatBidCoins(send.minor, scale),
                        clock,
                        send.extended,
                        Math.max(1L, extendByMs / 1000L)));
    }

    private void resetHighAnnounce() {
        cancelHighTask();
        lastHighAtMs = 0L;
    }

    private void cancelHighTask() {
        if (highTaskId >= 0 && plugin != null) {
            plugin.getServer().getScheduler().cancelTask(highTaskId);
            highTaskId = -1;
        }
        pendingHigh = null;
    }

    private CompletableFuture<Boolean> main(Supplier<Boolean> supplier) {
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        if (!enabledCheck.getAsBoolean()) {
            future.complete(false);
            return future;
        }
        try {
            mainExecutor.execute(
                    () -> {
                        try {
                            future.complete(Boolean.TRUE.equals(supplier.get()));
                        } catch (RuntimeException ex) {
                            logger.warning("auction task failed");
                            future.complete(false);
                        }
                    });
        } catch (RuntimeException ex) {
            logger.warning("auction schedule failed");
            future.complete(false);
        }
        return future;
    }

    private <T> CompletableFuture<T> async(Supplier<T> supplier, T fallbackOnDisabled) {
        if (!enabledCheck.getAsBoolean()) {
            return CompletableFuture.completedFuture(fallbackOnDisabled);
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            asyncExecutor.execute(
                    () -> {
                        try {
                            future.complete(supplier.get());
                        } catch (Throwable ex) {
                            future.completeExceptionally(ex);
                        }
                    });
        } catch (RuntimeException ex) {
            logger.warning("auction async schedule failed");
            future.complete(fallbackOnDisabled);
        }
        return future;
    }

    void setLotForTest(AuctionLot lot) {
        this.lot = lot;
    }

    AuctionLot lotForTest() {
        return lot;
    }

    boolean busyForTest() {
        return busy;
    }

    String placeCodeForTest() {
        return placeCode;
    }

    CompletableFuture<Boolean> placeForTest(UUID playerId, String name, long minor, long nowMs) {
        return place(new Attempt(playerId, name, minor, nowMs));
    }

    void bootCancelForTest(ControlContext ctx) {
        bootCancel(ctx);
    }

    CompletableFuture<Boolean> sweepForTest(ControlContext ctx, UUID lotId, String keepNetHoldId) {
        String keepTax =
                (lot != null && !lot.taxReleased && lot.standing != null)
                        ? lot.standing.taxHoldId
                        : null;
        return sweep(ctx, lotId, keepNetHoldId, keepTax, collectSweepBuyers(lot));
    }

    CompletableFuture<Boolean> settleMoneyForTest(ControlContext ctx, UUID lotId, AuctionLot.Hold win) {
        return settleMoney(ctx, lotId, win);
    }

    void setRecoveredForTest(boolean recovered) {
        this.recovered = recovered;
    }

    void setBrokenFileForTest(boolean brokenFile) {
        this.brokenFile = brokenFile;
    }

    int taxPercentForTest() {
        return taxPercent;
    }

    int maxExtensionsForTest() {
        return maxExtensions;
    }
}
