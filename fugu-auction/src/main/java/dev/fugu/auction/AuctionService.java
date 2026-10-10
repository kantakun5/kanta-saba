package dev.fugu.auction;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * One listing at a time. Bids escrow the full amount as a net hold plus a tax hold.
 * Settle releases the tax hold, sinks that tax from the winner, then captures the net to the seller.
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

    private AuctionLot lot;
    private boolean busy;
    private boolean recovered;
    private boolean brokenFile;
    private volatile String placeMessage = "入札できません（残高不足）";
    private final ArrayDeque<Attempt> queue = new ArrayDeque<>();
    private volatile Snapshot snap = Snapshot.idle();

    private record Attempt(UUID playerId, String name, long minor, long nowMs) {}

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

    void tick() {
        if (!recovered) {
            recover();
            return;
        }
        if (lot == null || busy) {
            return;
        }
        long now = System.currentTimeMillis();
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
            tell(player, "出品データを読めないので止めました");
            return;
        }
        if (active()) {
            tell(player, "進行中のオークションがあります");
            return;
        }
        if (AuctionLogic.parseMajor(amountText) == null) {
            tell(player, "最低額は正の整数です。例: /auction sell 10");
            return;
        }
        Long minor = AuctionLogic.parseBidMinor(amountText, scale, maxMinor);
        if (minor == null) {
            tell(player, "金額が不正です");
            return;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (hand == null || hand.getType().isAir() || hand.getAmount() <= 0) {
            tell(player, "手に出すアイテムがありません");
            return;
        }
        String reject = BagSoftDep.rejectReason(hand);
        if (reject != null) {
            tell(player, reject);
            return;
        }
        Optional<ControlContext> ctx = economy.activeContext();
        if (ctx.isEmpty()) {
            tell(player, "いまは出品できません（Core 未ACTIVE）");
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
        lot = created;
        store.save(lot);
        publish();
        long seconds = Math.max(1L, announceMs / 1000L);
        broadcast(
                AuctionTexts.announce(
                        created.sellerName
                                + " が出品 "
                                + created.itemLabel
                                + " 最低 "
                                + AuctionLogic.formatMinor(minor, scale)
                                + "。"
                                + seconds
                                + "秒後に開始。"));
        tell(player, "出品しました");
    }

    void join(Player player) {
        if (lot == null) {
            tell(player, "参加できるオークションがありません");
            return;
        }
        if (lot.seller(player.getUniqueId())) {
            tell(player, "出品者は参加できません");
            return;
        }
        if (lot.phase != AuctionLot.Phase.ANNOUNCE) {
            tell(player, "入札開始後は参加できません");
            return;
        }
        if (!lot.participants.add(player.getUniqueId())) {
            tell(player, "参加済みです");
            return;
        }
        store.save(lot);
        publish();
        tell(player, "参加しました。開始後に正の整数だけ送ってください");
        broadcast(AuctionTexts.line(player.getName() + " が参加しました"));
    }

    void cancel(Player player) {
        if (lot == null || !lot.seller(player.getUniqueId())) {
            tell(player, "キャンセルできません");
            return;
        }
        if (lot.phase != AuctionLot.Phase.ANNOUNCE) {
            tell(player, "入札開始後はキャンセルできません");
            return;
        }
        if (busy) {
            tell(player, "処理中です");
            return;
        }
        byte[] item = lot.itemBytes;
        UUID seller = lot.sellerId;
        UUID lotId = lot.id;
        if (!give(seller, item)) {
            tell(player, "アイテムを戻せませんでした");
            return;
        }
        plugin.getLogger().info("auction return lot=" + lotId + " reason=cancel");
        store.clear();
        lot = null;
        publish();
        broadcast(AuctionTexts.line("キャンセルしました。アイテムを返しました"));
    }

    void status(Player player) {
        if (lot == null) {
            tell(player, "進行中の出品はありません。/auction sell <最低額>");
            return;
        }
        String phase =
                switch (lot.phase) {
                    case ANNOUNCE -> "告知中";
                    case BIDDING -> "入札中";
                    case SETTLING -> "精算中";
                    default -> lot.phase.name();
                };
        tell(
                player,
                phase
                        + " "
                        + lot.itemLabel
                        + " 最低 "
                        + AuctionLogic.formatMinor(lot.minMinor, scale)
                        + " 最高 "
                        + AuctionLogic.formatMinor(lot.currentHighMinor(), scale));
    }

    void handleBid(UUID playerId, String name, String text) {
        Long minor = AuctionLogic.parseBidMinor(text, scale, maxMinor);
        if (minor == null) {
            tell(playerId, "金額が不正です");
            return;
        }
        queue.add(new Attempt(playerId, name, minor, System.currentTimeMillis()));
        pump();
    }

    void onQuit(Player player) {
        if (lot != null) {
            lot.noteLogout(player.getUniqueId());
        }
    }

    void onJoin(Player player) {
        int delivered = pending.deliver(player);
        if (delivered > 0) {
            tell(player, "未受取のオークション品を " + delivered + " 個受け取りました");
        }
        if (lot != null && lot.participant(player.getUniqueId()) && lot.phase == AuctionLot.Phase.BIDDING) {
            tell(player, "入札中です。正の整数だけ送ってください");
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
        store.save(lot);
        publish();
        broadcast(AuctionTexts.line("入札開始。正の整数だけ送ってください"));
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
            tell(next.playerId, "入札は終わっています");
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
            tell(next.playerId, AuctionTexts.bidReason(code));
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
                                                tell(next.playerId, placeMessage);
                                            }
                                            tick();
                                            pump();
                                            return true;
                                        }));
    }

    private CompletableFuture<Boolean> place(Attempt next) {
        Optional<ControlContext> ctxOpt = economy.activeContext();
        if (ctxOpt.isEmpty() || economy.currency().isEmpty() || lot == null) {
            placeMessage = "いまは入札できません（Core 未ACTIVE）";
            return CompletableFuture.completedFuture(false);
        }
        ControlContext ctx = ctxOpt.get();
        UUID lotId = lot.id;
        UUID sellerId = lot.sellerId;
        int seq = lot.nextSeq++;
        long tax = AuctionLogic.taxMinor(next.minor, taxPercent);
        long net = next.minor - tax;
        if (net <= 0) {
            placeMessage = "金額が不正です";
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
                                    placeMessage = "前の入札を戻せませんでした";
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
                                                        placeMessage = "入札できません（残高不足）";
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
                                placeMessage = "入札できません（残高不足）";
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
                            broadcast(
                                    AuctionTexts.line(
                                            held.playerName
                                                    + " が "
                                                    + AuctionLogic.formatMinor(held.amountMinor, scale)
                                                    + " で入札"));
                            if (extended) {
                                broadcast(
                                        AuctionTexts.line(
                                                "終了を" + Math.max(1L, extendByMs / 1000L) + "秒延長しました"));
                            }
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
                                                                            "入札が抜かれました。仮押さえを返しました");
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
        }
        Optional<ControlContext> ctxOpt = economy.activeContext();
        if (ctxOpt.isEmpty()) {
            busy = false;
            plugin.getLogger().warning("auction settle deferred core inactive");
            return;
        }
        ControlContext ctx = ctxOpt.get();
        if (lot.standing == null || !lot.standing.hasNetHold()) {
            finishReturn(lot.sellerId, lot.itemBytes, lot.id, "no-bid", "入札がありません。アイテムを返しました");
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
                                            if (!lot.itemDelivered) {
                                                if (!give(win.playerId, lot.itemBytes)) {
                                                    busy = false;
                                                    return true;
                                                }
                                                lot.itemDelivered = true;
                                                store.save(lot);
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
                                                                    + win.netMinor);
                                            broadcast(
                                                    AuctionTexts.line(
                                                            "落札 "
                                                                    + win.playerName
                                                                    + " が "
                                                                    + AuctionLogic.formatMinor(win.amountMinor, scale)
                                                                    + " 税 "
                                                                    + AuctionLogic.formatMinor(win.taxMinor, scale)
                                                                    + " 出品者へ "
                                                                    + AuctionLogic.formatMinor(win.netMinor, scale)));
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
                                            return CompletableFuture.completedFuture(null);
                                        }
                                        return economy.sink(lotId, "sink", win.playerId, win.taxMinor, ctx);
                                    })
                            .thenCompose(
                                    sinkRes ->
                                            main(
                                                    () -> {
                                                        if (!AuctionEconomy.ok(sinkRes)
                                                                || lot == null
                                                                || !lot.id.equals(lotId)) {
                                                            return false;
                                                        }
                                                        lot.sinkDone = true;
                                                        lot.sinkOperationId =
                                                                sinkRes.operationId().orElseThrow().value();
                                                        store.save(lot);
                                                        return true;
                                                    }));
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

    private void finishReturn(UUID playerId, byte[] item, UUID lotId, String reason, String message) {
        if (!give(playerId, item)) {
            busy = false;
            return;
        }
        plugin.getLogger().info("auction return lot=" + lotId + " reason=" + reason);
        broadcast(AuctionTexts.line(message));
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
        UUID lotId = lot.id;
        UUID seller = lot.sellerId;
        byte[] item = lot.itemBytes.clone();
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
                                            if (!give(seller, item)) {
                                                busy = false;
                                                return true;
                                            }
                                            plugin.getLogger().info("auction return lot=" + lotId + " reason=restart");
                                            broadcast(AuctionTexts.line("再起動のため取り消しました。アイテムを返しました"));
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

    private boolean give(UUID playerId, byte[] bytes) {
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
            tell(player, "入りきらなかった分は、インベントリを空けて再ログインすると受け取れます");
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
        if (lot == null) {
            snap = Snapshot.idle();
            return;
        }
        snap = new Snapshot(lot.phase == AuctionLot.Phase.BIDDING, lot.sellerId, Set.copyOf(lot.participants));
    }

    private void broadcast(net.kyori.adventure.text.Component component) {
        Bukkit.broadcast(component);
    }

    private void tell(Player player, String body) {
        if (player != null) {
            player.sendMessage(AuctionTexts.line(body));
        }
    }

    private void tell(UUID playerId, String body) {
        Player player = Bukkit.getPlayer(playerId);
        if (player != null) {
            tell(player, body);
        }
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
