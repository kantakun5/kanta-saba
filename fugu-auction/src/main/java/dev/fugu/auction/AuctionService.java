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
import java.util.function.Supplier;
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
    private final int scale;
    private final int taxPercent;
    private final long announceMs;
    private final long bidMs;
    private final long extendWithinMs;
    private final long extendByMs;
    private final long debounceMs;
    private final long maxMinor;

    private static final long HIGH_GAP_MS = 3_000L;

    private AuctionLot lot;
    private boolean busy;
    private boolean recovered;
    private boolean brokenFile;
    private volatile String placeCode = "broke";
    private final ArrayDeque<Attempt> queue = new ArrayDeque<>();
    private volatile Snapshot snap = Snapshot.idle();
    private final Set<UUID> outsiderHints = ConcurrentHashMap.newKeySet();
    private UUID snapLotId;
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
        this.plugin = plugin;
        this.economy = economy;
        this.store = store;
        this.pending = pending;
        this.scale = scale;
        this.taxPercent = taxPercent;
        this.announceMs = announceMs;
        this.bidMs = bidMs;
        this.extendWithinMs = extendWithinMs;
        this.extendByMs = extendByMs;
        this.debounceMs = debounceMs;
        this.maxMinor = maxMinor;
    }

    Snapshot snapshot() {
        return snap;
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
            plugin.getLogger().warning("auction tick failed");
        }
    }

    void sell(Player player, String amountText) {
        if (brokenFile) {
            tell(player, AuctionTexts.brokenStore());
            return;
        }
        if (active()) {
            tell(player, AuctionTexts.inProgress(itemView(lot.itemBytes), remainClock()));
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
        if (hand == null || hand.getType().isAir() || hand.getAmount() <= 0) {
            tell(player, AuctionTexts.noItem());
            return;
        }
        String reject = BagSoftDep.rejectReason(hand);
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
        player.getInventory().setItemInMainHand(null);
        AuctionLot created = new AuctionLot();
        created.id = UUID.randomUUID();
        created.sellerId = player.getUniqueId();
        created.sellerName = player.getName();
        created.itemBytes = taken.serializeAsBytes();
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
        Component shown = AuctionTexts.item(taken);
        broadcast(AuctionTexts.announced(created.sellerName, shown, AuctionLogic.formatBidCoins(minor, scale)));
        broadcast(AuctionTexts.announceStart(AuctionLogic.formatLead(announceMs)));
    }

    void join(Player player) {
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
        plugin.getLogger().info("auction return lot=" + lotId + " reason=cancel");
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
        int delivered = pending.deliver(player);
        if (delivered > 0) {
            tell(player, AuctionTexts.claimed(delivered));
        }
        if (lot != null && lot.phase == AuctionLot.Phase.BIDDING) {
            showBar(player);
            if (lot.participant(player.getUniqueId())) {
                tell(player, AuctionTexts.stillBidding());
            }
        }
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
                    plugin.getLogger().warning("auction lot left unread");
                }
                return;
            }
        }
        Optional<ControlContext> ctx = economy.activeContext();
        if (ctx.isEmpty()) {
            plugin.getLogger().warning("auction recover deferred core inactive");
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

    private void startBidding(long now) {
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
        plugin.getLogger().info("auction bidding lot=" + lot.id);
    }

    private void pump() {
        if (busy) {
            return;
        }
        Attempt next = queue.poll();
        if (next == null) {
            return;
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
            plugin.getLogger().info("auction bid reject code=" + code + " player=" + next.name);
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
        int seq = lot.nextSeq++;
        long tax = AuctionLogic.taxMinor(next.minor, taxPercent);
        long net = next.minor - tax;
        if (net <= 0) {
            placeCode = "bad";
            return CompletableFuture.completedFuture(false);
        }
        AuctionLot.Hold prev = lot.standing;
        boolean same = prev != null && next.playerId.equals(prev.playerId);
        if (same) {
            lot.standing = null;
            store.save(lot);
            publish();
            return releaseHold(lotId, prev, ctx)
                    .thenCompose(
                            released -> {
                                if (!released) {
                                    placeCode = "release";
                                    return main(
                                            () -> {
                                                if (lot != null && lot.id.equals(lotId)) {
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
        }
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
                                            lot.bidEndsAtMs, nowMs, extendWithinMs, extendByMs);
                            boolean extended = updated != lot.bidEndsAtMs;
                            lot.bidEndsAtMs = updated;
                            store.save(lot);
                            publish();
                            queueHigh(held.playerName, held.amountMinor, extended);
                            plugin
                                    .getLogger()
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
                                                                    plugin
                                                                            .getLogger()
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
                            if (!AuctionEconomy.ok(netRes)) {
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
                                                if (!AuctionEconomy.ok(taxRes)) {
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
        Attempt again = new Attempt(old.playerId, old.playerName, old.amountMinor, old.atMs);
        return holdNew(lotId, sellerId, old.seq, again, old.netMinor, old.taxMinor, true, ctx);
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
            plugin.getLogger().warning("auction settle deferred core inactive");
            return;
        }
        ControlContext ctx = ctxOpt.get();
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
                                                plugin.getLogger().warning("auction settle retry lot=" + lotId);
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
                                            plugin
                                                    .getLogger()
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
        boolean alreadySunk = lot.sinkDone;
        boolean alreadyCaptured = lot.captureDone;
        CompletableFuture<Boolean> sunk;
        if (alreadySunk) {
            sunk = CompletableFuture.completedFuture(true);
        } else if (win.taxMinor <= 0) {
            sunk =
                    main(
                            () -> {
                                if (lot == null || !lot.id.equals(lotId)) {
                                    return false;
                                }
                                lot.sinkDone = true;
                                lot.sinkOperationId = "none";
                                store.save(lot);
                                return true;
                            });
        } else if (win.taxHoldId == null) {
            sunk = CompletableFuture.completedFuture(false);
        } else {
            sunk =
                    economy.release(lotId, "settle-release-tax", win.taxHoldId, ctx)
                            .thenCompose(
                                    rel -> {
                                        if (!AuctionEconomy.ok(rel)) {
                                            return CompletableFuture.completedFuture(false);
                                        }
                                        return economy
                                                .collectTax(
                                                        lotId,
                                                        win.playerId,
                                                        win.taxMinor,
                                                        ctx,
                                                        taxFallbackMark(lotId))
                                                .thenCompose(
                                                        result ->
                                                                main(
                                                                        () ->
                                                                                applyTaxRoute(
                                                                                        lotId, result)));
                                    });
        }
        return sunk.thenCompose(
                        ok -> {
                            if (!ok || alreadyCaptured) {
                                return CompletableFuture.completedFuture(ok);
                            }
                            return economy
                                    .capture(lotId, "capture", win.netHoldId, ctx)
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
                                                                        cap.operationId().orElseThrow().value();
                                                                store.save(lot);
                                                                return true;
                                                            }));
                        })
                .thenCompose(
                        ok -> {
                            if (!ok) {
                                return CompletableFuture.completedFuture(false);
                            }
                            return sweep(ctx, lotId, win.netHoldId);
                        });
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
                return lot != null && lot.id.equals(lotId) && lot.taxFallback;
            }

            @Override
            public void markPending() {
                if (lot != null && lot.id.equals(lotId)) {
                    lot.taxFallback = true;
                    store.save(lot);
                }
            }
        };
    }

    private void finishReturn(UUID playerId, byte[] item, UUID lotId, String reason) {
        if (!give(playerId, item, false)) {
            busy = false;
            return;
        }
        String sellerName = lot == null ? "" : lot.sellerName;
        plugin.getLogger().info("auction return lot=" + lotId + " reason=" + reason);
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
        releaseKnown(lotId, ctx)
                .thenCompose(ok -> sweep(ctx, lotId, null))
                .whenComplete(
                        (ok, err) ->
                                main(
                                        () -> {
                                            if (lot == null || !lot.id.equals(lotId)) {
                                                busy = false;
                                                return true;
                                            }
                                            if (err != null || !Boolean.TRUE.equals(ok)) {
                                                plugin.getLogger().warning("auction restart release retry lot=" + lotId);
                                                busy = false;
                                                return true;
                                            }
                                            if (!give(seller, item, false)) {
                                                busy = false;
                                                return true;
                                            }
                                            plugin.getLogger().info("auction return lot=" + lotId + " reason=restart");
                                            broadcast(AuctionTexts.restarted());
                                            for (UUID bidder : bidders) {
                                                tell(bidder, AuctionTexts.personalRestarted());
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

    private CompletableFuture<Boolean> sweep(ControlContext ctx, UUID lotId, String keepNetHoldId) {
        List<UUID> buyers = new ArrayList<>();
        if (lot != null) {
            buyers.addAll(lot.participants);
            if (lot.standing != null && lot.standing.playerId != null) {
                buyers.add(lot.standing.playerId);
            }
            for (AuctionLot.Hold hold : lot.stale) {
                if (hold.playerId != null) {
                    buyers.add(hold.playerId);
                }
            }
        }
        List<CurrencyService.OpenHold> open = new ArrayList<>();
        for (UUID buyer : buyers) {
            for (CurrencyService.OpenHold hold : economy.listOpen(buyer, ctx)) {
                if (!AuctionEconomy.REASON.equals(hold.reason())) {
                    continue;
                }
                if (keepNetHoldId != null && keepNetHoldId.equals(hold.operationId().value())) {
                    continue;
                }
                open.add(hold);
            }
        }
        CompletableFuture<Boolean> chain = CompletableFuture.completedFuture(true);
        for (CurrencyService.OpenHold hold : open) {
            String step = "sweep-" + hold.operationId().value();
            chain =
                    chain.thenCompose(
                            ok ->
                                    economy.release(lotId, step, hold.operationId().value(), ctx)
                                            .thenApply(res -> ok && AuctionEconomy.ok(res)));
        }
        return chain;
    }

    private boolean give(UUID playerId, byte[] bytes, boolean winnerLine) {
        if (playerId == null || bytes == null || bytes.length == 0) {
            plugin.getLogger().warning("auction missing item");
            return false;
        }
        ItemStack stack;
        try {
            stack = ItemStack.deserializeBytes(bytes);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("auction item decode failed");
            return false;
        }
        ItemStack shown = stack.clone();
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            pending.enqueue(playerId, stack);
            return true;
        }
        var leftover = player.getInventory().addItem(stack);
        if (!leftover.isEmpty()) {
            for (ItemStack extra : leftover.values()) {
                pending.enqueue(playerId, extra);
            }
            tell(player, AuctionTexts.inventoryFull());
            return true;
        }
        if (winnerLine) {
            tell(player, AuctionTexts.delivered(AuctionTexts.item(shown)));
        }
        return true;
    }

    private boolean active() {
        return lot != null
                && (lot.phase == AuctionLot.Phase.ANNOUNCE
                        || lot.phase == AuctionLot.Phase.BIDDING
                        || lot.phase == AuctionLot.Phase.SETTLING);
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
        Bukkit.broadcast(component);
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
        if (playerId == null) {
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

    private Component itemView(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return AuctionTexts.white("アイテム");
        }
        try {
            return AuctionTexts.item(ItemStack.deserializeBytes(bytes));
        } catch (RuntimeException ex) {
            return AuctionTexts.white("アイテム");
        }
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
        if (lot.standing != null && lot.standing.playerId != null && lot.currentHighMinor() > 0L) {
            Player leader = Bukkit.getPlayer(lot.standing.playerId);
            if (leader != null && leader.isOnline()) {
                leader.sendActionBar(
                        AuctionTexts.actionLead(AuctionLogic.formatBidCoins(lot.currentHighMinor(), scale)));
            }
        }
    }

    private void syncBar(long remaining) {
        if (lot == null || lot.phase != AuctionLot.Phase.BIDDING) {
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
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.hideBossBar(bar);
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
            if (highTaskId >= 0) {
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
        if (highTaskId >= 0) {
            plugin.getServer().getScheduler().cancelTask(highTaskId);
            highTaskId = -1;
        }
        pendingHigh = null;
    }

    private CompletableFuture<Boolean> main(Supplier<Boolean> supplier) {
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        if (!plugin.isEnabled()) {
            future.complete(false);
            return future;
        }
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            try {
                                future.complete(Boolean.TRUE.equals(supplier.get()));
                            } catch (RuntimeException ex) {
                                plugin.getLogger().warning("auction task failed");
                                future.complete(false);
                            }
                        });
        return future;
    }
}
