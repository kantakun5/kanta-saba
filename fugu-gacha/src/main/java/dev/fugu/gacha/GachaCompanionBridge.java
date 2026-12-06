package dev.fugu.gacha;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.gacha.GachaWireCodec.GachaAction;
import dev.fugu.gacha.GachaWireCodec.GachaSnapshot;
import dev.fugu.gacha.GachaWireCodec.PullOutcome;
import dev.fugu.gacha.GachaWireCodec.TicketStock;
import java.util.ArrayList;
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
    }

    private final JavaPlugin plugin;
    private final GachaPullService pullService;
    private final GachaMenuGui menuGui;
    private final CurrencyId currencyId;
    private final int scale;
    private final Set<UUID> classicOptOut = ConcurrentHashMap.newKeySet();
    private final Map<UUID, SessionState> sessions = new ConcurrentHashMap<>();
    private final AtomicLong eventCounter = new AtomicLong(1L);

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
        selectDefaultRarityIfEmpty(player, st);
        pushSnapshot(player, st);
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

    private void handleAction(Player player, SessionState st, GachaAction action) {
        switch (action.type()) {
            case "OPEN" -> {
                st.open = true;
                st.animPhase = "IDLE";
                st.notice = "";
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
                        });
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
                        player, target, 1, result -> applyPullResult(player, st, result));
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
                        player, target, effective, result -> applyPullResult(player, st, result));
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
                                pushSnapshot(player, st);
                            }
                        });
            }
            case "CLAIM" -> {
                int claimed = pullService.claimPending(player);
                int remaining = pullService.pending().size(player.getUniqueId());
                if (claimed > 0) {
                    st.notice = "未受取 " + claimed + " 件を受け取りました";
                } else if (remaining > 0) {
                    st.notice = "インベントリの空きが足りません（未受取 " + remaining + " 件）";
                } else {
                    st.notice = "未受取はありません";
                }
                pushSnapshot(player, st);
            }
            case "RESUME" -> {
                if (st.pendingSpin || pullService.isBusy(player.getUniqueId())) {
                    st.notice = "ガチャ処理中です — 少し待ってからもう一度";
                    pushSnapshot(player, st);
                } else if (pullService.sessions().get(player.getUniqueId()) == null) {
                    st.notice = "再開できるガチャはありません";
                    pushSnapshot(player, st);
                } else {
                    st.open = false;
                    st.pendingSpin = false;
                    pushSnapshot(player, st);
                    pullService.resume(player);
                }
            }
            case "CLASSIC" -> {
                st.open = false;
                st.pendingSpin = false;
                pushSnapshot(player, st);
                menuGui.open(player);
            }
            case "CLOSE" -> {
                st.open = false;
                st.pendingSpin = false;
                pushSnapshot(player, st);
            }
            case "REROLL_ITEM" -> handleReroll(player, st, GachaRerollMode.ITEM);
            case "REROLL_ENCHANT" -> handleReroll(player, st, GachaRerollMode.ENCHANT);
            case "REROLL_LEVEL" -> handleReroll(player, st, GachaRerollMode.LEVEL);
            case "REROLL_FULL" -> handleReroll(player, st, GachaRerollMode.FULL);
            default -> {}
        }
    }

    private void handleReroll(Player player, SessionState st, GachaRerollMode mode) {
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
            pushSnapshot(player, st);
            return;
        }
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
        int pendingCount = pullService.pending().size(id);
        GachaSessionStore.Session resumeSession = pullService.sessions().get(id);
        boolean hasResumeSession = resumeSession != null;
        boolean inFlight = st.pendingSpin || pullService.isBusy(id);
        boolean canReroll =
                pullService.rerollEnabled()
                        && resumeSession != null
                        && resumeSession.revealed()
                        && !resumeSession.rerollUsed();
        GachaTicketItems.Rarity rerollRarity =
                resumeSession != null
                        ? GachaPullService.parseRarity(resumeSession.ticketRarity()).orElse(sel)
                        : sel;
        long rerollItem = pullService.rerollCostMinor(rerollRarity, GachaRerollMode.ITEM);
        long rerollEnchant = pullService.rerollCostMinor(rerollRarity, GachaRerollMode.ENCHANT);
        long rerollLevel = pullService.rerollCostMinor(rerollRarity, GachaRerollMode.LEVEL);
        st.seq++;
        return new GachaSnapshot(
                st.open,
                st.seq,
                st.eventId,
                playerBalanceMinor(player),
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

    private long playerBalanceMinor(Player player) {
        if (player == null) {
            return 0L;
        }
        try {
            RegisteredServiceProvider<CurrencyService> curRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> ctrlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (curRsp == null || ctrlRsp == null) {
                return 0L;
            }
            ControlPlaneService.StatusResult status = ctrlRsp.getProvider().status();
            if (status.errorCode() != FuguErrorCode.OK || status.adoptedContext().isEmpty()) {
                return 0L;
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
                return Math.max(0L, bal.balance().get().amountMinor());
            }
        } catch (RuntimeException ignored) {
            // best effort
        }
        return 0L;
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
