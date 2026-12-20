package dev.fugu.raid;

import dev.fugu.raid.RaidUiWireCodec.Action;
import dev.fugu.raid.RaidUiWireCodec.IncomingInviteInfo;
import dev.fugu.raid.RaidUiWireCodec.OnlineCandidateInfo;
import dev.fugu.raid.RaidUiWireCodec.PartyMemberInfo;
import dev.fugu.raid.RaidUiWireCodec.PlayerStatsInfo;
import dev.fugu.raid.RaidUiWireCodec.RankingRowInfo;
import dev.fugu.raid.RaidUiWireCodec.Snapshot;
import dev.fugu.raid.RaidUiWireCodec.TierInfo;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;

/**
 * Bidirectional Companion bridge for Fugu Raid over {@code fugu:raid_ui_s2c} ({@code FRU1} v1)
 * and {@code fugu:raid_ui_c2s} ({@code FRA1} v1).
 */
public final class RaidCompanionBridge implements PluginMessageListener, Listener {
    public static final long ACTION_COOLDOWN_MS = 120L;

    private final JavaPlugin plugin;
    private final RaidConfig config;
    private final RaidWorldService worldService;
    private final RaidRunService runService;
    private final RaidMobService mobService;
    private final RaidLobbyService lobbyService;
    private final RaidLobbyGui lobbyGui;
    private final RaidStatsStore statsStore;
    private final RaidArtifactExchangeService exchangeService;
    private final RaidEntryBillingService entryBillingService;

    private final Set<UUID> openViewers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, AtomicLong> seqByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cachedBalanceMinor = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastActionMs = new ConcurrentHashMap<>();
    private volatile BukkitTask refreshTask;
    private UUID suppressedSelfRefreshUuid;

    public RaidCompanionBridge(
            JavaPlugin plugin,
            RaidConfig config,
            RaidWorldService worldService,
            RaidRunService runService,
            RaidMobService mobService,
            RaidLobbyService lobbyService,
            RaidLobbyGui lobbyGui,
            RaidStatsStore statsStore,
            RaidArtifactExchangeService exchangeService,
            RaidEntryBillingService entryBillingService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.worldService = Objects.requireNonNull(worldService, "worldService");
        this.runService = Objects.requireNonNull(runService, "runService");
        this.mobService = mobService;
        this.lobbyService = Objects.requireNonNull(lobbyService, "lobbyService");
        this.lobbyGui = lobbyGui;
        this.statsStore = statsStore;
        this.exchangeService = exchangeService;
        this.entryBillingService = entryBillingService;
    }

    public void registerChannels() {
        if (plugin.getServer() != null) {
            plugin.getServer()
                    .getMessenger()
                    .registerOutgoingPluginChannel(plugin, RaidUiWireCodec.S2C_CHANNEL);
            plugin.getServer()
                    .getMessenger()
                    .registerIncomingPluginChannel(plugin, RaidUiWireCodec.C2S_CHANNEL, this);
        }
        if (Bukkit.getServer() != null && Bukkit.getScheduler() != null) {
            refreshTask =
                    Bukkit.getScheduler().runTaskTimer(plugin, this::tickOpenViewers, 20L, 20L);
        }
    }

    public void shutdown() {
        BukkitTask task = this.refreshTask;
        this.refreshTask = null;
        if (task != null) {
            try {
                task.cancel();
            } catch (RuntimeException | LinkageError ignored) {
                plugin.getLogger()
                        .fine("Raid companion refresh task cancel failed: " + ignored.getMessage());
            }
        }
        if (plugin.getServer() != null) {
            try {
                plugin.getServer()
                        .getMessenger()
                        .unregisterOutgoingPluginChannel(plugin, RaidUiWireCodec.S2C_CHANNEL);
                plugin.getServer()
                        .getMessenger()
                        .unregisterIncomingPluginChannel(plugin, RaidUiWireCodec.C2S_CHANNEL, this);
            } catch (RuntimeException | LinkageError ignored) {
                plugin.getLogger()
                        .fine("Raid companion channel unregister failed: " + ignored.getMessage());
            }
        }
        openViewers.clear();
        seqByPlayer.clear();
        cachedBalanceMinor.clear();
        lastActionMs.clear();
        suppressedSelfRefreshUuid = null;
    }

    public boolean open(Player player, int initialTab) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        if (!player.hasPermission("fugu.raid.use")) {
            player.sendMessage("§cpermission denied");
            return false;
        }
        if (isInRaidOrActive(player)) {
            player.sendMessage("§cレイド内では専用UIを開けません（脱出後にロビーからご利用ください）。");
            return false;
        }
        int tab = initialTab;
        if (tab < 0 || tab > 4) {
            tab = 0;
        }
        if (tab == 4 && !player.hasPermission("fugu.raid.admin")) {
            tab = 0;
        }
        UUID uuid = player.getUniqueId();
        openViewers.add(uuid);
        sendSnapshot(player, tab, true, "", "info");
        refreshBalanceAsync(uuid);
        return true;
    }

    public void refreshIfOpen(UUID playerId) {
        refreshIfOpen(playerId, "", "info");
    }

    public void refreshIfOpen(UUID playerId, String notice, String noticeTone) {
        if (playerId == null || !openViewers.contains(playerId) || Bukkit.getServer() == null) {
            return;
        }
        if (playerId.equals(suppressedSelfRefreshUuid)
                && (notice == null || notice.isEmpty())) {
            return;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            cleanupPlayer(playerId);
            return;
        }
        if (isInRaidOrActive(player)) {
            openViewers.remove(playerId);
            sendSnapshot(player, -1, false, "レイドへ移動したため専用UIを閉じました", "warn");
            return;
        }
        sendSnapshot(player, -1, true, notice, noticeTone);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event != null && event.getPlayer() != null) {
            cleanupPlayer(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        if (event == null || event.getPlayer() == null) {
            return;
        }
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        if (isInRaidOrActive(player) && openViewers.remove(uuid)) {
            sendSnapshot(player, -1, false, "レイドへ移動したため専用UIを閉じました", "warn");
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!RaidUiWireCodec.C2S_CHANNEL.equals(channel) || player == null || !player.isOnline()) {
            return;
        }
        final Action action;
        try {
            action = RaidUiWireCodec.decodeActionC2S(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().log(Level.FINE, "bad raid_ui_c2s from " + player.getName(), ex);
            return;
        }
        UUID uuid = player.getUniqueId();
        if (!player.hasPermission("fugu.raid.use")) {
            openViewers.remove(uuid);
            return;
        }
        if (isInRaidOrActive(player)) {
            openViewers.remove(uuid);
            sendSnapshot(player, -1, false, "レイド内では操作できません", "danger");
            return;
        }
        String act = action.action();
        if (!"close".equals(act) && !"refresh".equals(act)) {
            long now = System.currentTimeMillis();
            Long prev = lastActionMs.get(uuid);
            if (prev != null && now - prev < ACTION_COOLDOWN_MS) {
                return;
            }
            lastActionMs.put(uuid, now);
        }
        if (RaidUiWireCodec.ADMIN_ACTIONS.contains(act)
                && !player.hasPermission("fugu.raid.admin")) {
            sendSnapshot(player, -1, openViewers.contains(uuid), "OP権限が必要です（操作を拒否しました）", "danger");
            return;
        }
        if (!"close".equals(act)) {
            openViewers.add(uuid);
        }
        UUID prevSuppressed = this.suppressedSelfRefreshUuid;
        this.suppressedSelfRefreshUuid = uuid;
        try {
            handleAction(player, action);
        } finally {
            this.suppressedSelfRefreshUuid = prevSuppressed;
        }
    }

    private void handleAction(Player player, Action action) {
        UUID uuid = player.getUniqueId();
        switch (action.action()) {
            case "close" -> {
                openViewers.remove(uuid);
                sendSnapshot(player, -1, false, "", "info");
            }
            case "refresh" -> {
                openViewers.add(uuid);
                sendSnapshot(player, -1, true, "最新の状態に更新しました", "info");
                refreshBalanceAsync(uuid);
            }
            case "select_tier" -> {
                RaidTier tier = RaidTier.fromArg(action.arg());
                if (tier == null) {
                    sendSnapshot(player, -1, true, "不明な難易度です", "warn");
                    return;
                }
                RaidLobbyService.ActionOutcome outcome = lobbyService.selectTier(uuid, tier);
                if (outcome == RaidLobbyService.ActionOutcome.NOT_LEADER) {
                    sendSnapshot(player, -1, true, "パーティリーダーのみ難易度を変更できます", "warn");
                } else if (outcome == RaidLobbyService.ActionOutcome.SUCCESS) {
                    sendSnapshot(
                            player,
                            -1,
                            true,
                            "難易度を変更しました: " + tier.displayName(),
                            "ok");
                } else {
                    sendSnapshot(player, -1, true, "難易度を変更できませんでした", "warn");
                }
            }
            case "start_run" -> handleStartRun(player);
            case "join_run" -> handleJoinRun(player);
            case "cancel_wait" -> {
                if (runService.handleLeave(player)) {
                    sendSnapshot(player, -1, true, "レイド開始の待機をキャンセルしました", "ok");
                    refreshBalanceAsync(uuid);
                } else {
                    sendSnapshot(player, -1, true, "キャンセル可能な待機状態ではありません", "warn");
                }
            }
            case "party_create" -> {
                RaidLobbyService.ActionOutcome outcome = lobbyService.createParty(uuid);
                if (outcome == RaidLobbyService.ActionOutcome.SUCCESS) {
                    sendSnapshot(player, -1, true, "レイドパーティを作成しました", "ok");
                } else {
                    sendSnapshot(player, -1, true, "既にパーティに参加しています", "warn");
                }
            }
            case "party_leave" -> {
                RaidLobbyService.ActionOutcome outcome = lobbyService.leaveParty(uuid);
                if (outcome == RaidLobbyService.ActionOutcome.SUCCESS) {
                    sendSnapshot(player, -1, true, "パーティから離脱しました", "info");
                } else {
                    sendSnapshot(player, -1, true, "パーティに参加していません", "warn");
                }
            }
            case "party_ready" -> {
                RaidLobbyService.ActionOutcome outcome = lobbyService.toggleReady(uuid);
                if (outcome == RaidLobbyService.ActionOutcome.NOT_IN_PARTY) {
                    sendSnapshot(player, -1, true, "ソロモードは常に準備完了です", "info");
                } else {
                    RaidParty party = lobbyService.partyOf(uuid);
                    boolean ready = party != null && party.isReady(uuid);
                    sendSnapshot(
                            player,
                            -1,
                            true,
                            ready ? "準備完了（Ready）にしました" : "準備完了を解除しました",
                            "ok");
                }
            }
            case "party_invite" -> handlePartyInvite(player, action.arg());
            case "party_accept" -> handlePartyAccept(player, action.arg());
            case "party_kick" -> handlePartyKick(player, action.arg());
            case "sell_artifacts" -> handleSellArtifacts(player);
            case "open_classic" -> {
                openViewers.remove(uuid);
                sendSnapshot(player, -1, false, "", "info");
                if (lobbyGui != null) {
                    lobbyGui.open(player);
                }
            }
            case "op_end" -> {
                if (!runService.isRunActiveOrStarting()) {
                    sendSnapshot(player, -1, true, "進行中のレイドランはありません", "warn");
                } else {
                    runService.endRunByAdmin(player);
                    sendSnapshot(player, -1, true, "レイド強制終了を実行しました", "ok");
                }
            }
            case "op_rebuild" -> handleOpRebuild(player, action.arg());
            case "op_resetcd" -> handleOpResetCooldown(player, action.arg());
            case "op_give_samples" -> {
                int count = RaidItemShowcaseGui.giveShowcaseSamples(player);
                sendSnapshot(player, -1, true, "確認用アイテム " + count + " 種を付与しました", "ok");
            }
            default -> {}
        }
    }

    /**
     * B-230 G7-M40-11 (patrol P2-1): only players who are currently viewing the UI are
     * notified — on confirmed success their UI closes; on failure it stays open with a notice
     * (wait-cancel remains available via {@code cancel_wait}). Players who never opened (or
     * already closed) the UI are never force-opened by a start/join callback.
     */
    private void closeViewerOnConfirmed(UUID uuid, boolean confirmed, String failureNotice) {
        if (!openViewers.contains(uuid)) {
            return;
        }
        Player viewer = Bukkit.getPlayer(uuid);
        if (viewer == null || !viewer.isOnline()) {
            openViewers.remove(uuid);
            return;
        }
        if (confirmed) {
            openViewers.remove(uuid);
            sendSnapshot(viewer, -1, false, "", "info");
        } else {
            sendSnapshot(viewer, -1, true, failureNotice, "warn");
        }
    }

    private void handleStartRun(Player player) {
        UUID uuid = player.getUniqueId();
        if (runService.isBusy()) {
            sendSnapshot(player, -1, true, "現在別のレイドランが稼働中です。同一パーティのみ /raid join 可（ソロ開始ランは不可）。終了をお待ちください", "warn");
            return;
        }
        RaidParty party = lobbyService.partyOf(uuid);
        if (party == null) {
            RaidTier tier = lobbyService.preferredTier(uuid);
            // Do not close before validation/billing completes (B-230 G7-M40-11).
            runService.startRun(
                    player,
                    null,
                    tier,
                    confirmed ->
                            closeViewerOnConfirmed(
                                    uuid, confirmed, "レイドを開始できませんでした。状態を確認してください"));
            return;
        }
        if (!party.isLeader(uuid)) {
            sendSnapshot(player, -1, true, "パーティリーダーのみレイドを開始できます", "warn");
            return;
        }
        if (!party.isAllReady()) {
            sendSnapshot(player, -1, true, "全員が準備完了（Ready）になるまで開始できません", "warn");
            return;
        }
        RaidTier tier = party.selectedTier();
        List<UUID> memberIds = party.members();
        runService.startPartyRun(
                party,
                tier,
                null,
                confirmed -> {
                    for (UUID memberId : memberIds) {
                        closeViewerOnConfirmed(
                                memberId,
                                confirmed,
                                "レイドを開始できませんでした。状態を確認してください");
                    }
                });
    }

    private void handleJoinRun(Player player) {
        UUID uuid = player.getUniqueId();
        RaidRunState st = runService.state();
        if (st == RaidRunState.STARTING) {
            sendSnapshot(player, -1, true, "レイド準備中のため途中参加できません（開始後は同一パーティのみ /raid join 可）", "warn");
            return;
        }
        if (st != RaidRunState.ACTIVE) {
            sendSnapshot(player, -1, true, "進行中のレイドランはありません", "warn");
            return;
        }
        if (runService.hasParticipated(uuid)) {
            sendSnapshot(player, -1, true, "このレイドランにはすでに精算済みのため再参加できません", "warn");
            return;
        }
        // B-230 G7-M40-11: validated party/capacity/billing rechecks run inside joinRun;
        // the UI closes only when entry is actually confirmed.
        runService.joinRun(
                player,
                confirmed ->
                        closeViewerOnConfirmed(
                                uuid, confirmed, "レイドに参加できませんでした。状態を確認してください"));
    }

    private void handlePartyInvite(Player player, String rawTarget) {
        UUID uuid = player.getUniqueId();
        if (rawTarget == null || rawTarget.isBlank()) {
            sendSnapshot(player, -1, true, "招待対象を指定してください", "warn");
            return;
        }
        Player target = resolveOnlinePlayer(rawTarget);
        if (target == null || !target.isOnline()) {
            sendSnapshot(player, -1, true, "対象プレイヤーが見つかりません: " + rawTarget, "warn");
            return;
        }
        if (target.getUniqueId().equals(uuid)) {
            sendSnapshot(player, -1, true, "自分自身は招待できません", "warn");
            return;
        }
        if (isInRaidOrActive(target)) {
            sendSnapshot(player, -1, true, "相手は現在レイド内のため招待できません: " + target.getName(), "warn");
            return;
        }
        if (lobbyService.partyOf(uuid) == null) {
            lobbyService.getOrCreateSoloParty(uuid);
        }
        RaidLobbyService.ActionOutcome outcome = lobbyService.invitePlayer(uuid, target.getUniqueId());
        switch (outcome) {
            case SUCCESS -> {
                target.sendMessage(
                        "§e" + player.getName() + " からレイドパーティに招待されました！ /raid ui party または /raid party join "
                                + player.getName() + " で参加できます。");
                sendSnapshot(player, -1, true, target.getName() + " をパーティに招待しました（60秒有効）", "ok");
            }
            case NOT_LEADER -> sendSnapshot(player, -1, true, "パーティリーダーのみ招待できます", "warn");
            case TARGET_ALREADY_IN_PARTY -> sendSnapshot(player, -1, true, "相手は既に別パーティに参加しています", "warn");
            case PARTY_FULL -> sendSnapshot(player, -1, true, "パーティは最大" + RaidParty.MAX_MEMBERS + "人までです", "warn");
            default -> sendSnapshot(player, -1, true, "招待に失敗しました", "warn");
        }
    }

    private void handlePartyAccept(Player player, String rawLeader) {
        UUID uuid = player.getUniqueId();
        if (rawLeader == null || rawLeader.isBlank()) {
            sendSnapshot(player, -1, true, "招待元リーダーを指定してください", "warn");
            return;
        }
        UUID leaderId = parseUuidOrNull(rawLeader);
        Player leader = leaderId != null ? Bukkit.getPlayer(leaderId) : resolveOnlinePlayer(rawLeader);
        if (leaderId == null && leader != null) {
            leaderId = leader.getUniqueId();
        }
        if (leaderId == null) {
            sendSnapshot(player, -1, true, "招待元が見つかりません: " + rawLeader, "warn");
            return;
        }
        if (leader != null && isInRaidOrActive(leader)) {
            sendSnapshot(player, -1, true, "リーダーは現在レイド中のため参加できません", "warn");
            return;
        }
        RaidLobbyService.ActionOutcome outcome = lobbyService.joinParty(uuid, leaderId);
        switch (outcome) {
            case SUCCESS -> {
                String leaderName = leader != null ? leader.getName() : RaidLobbyService.resolvePlayerName(leaderId);
                if (leader != null && leader.isOnline()) {
                    leader.sendMessage("§a" + player.getName() + " がパーティに参加しました。");
                }
                sendSnapshot(player, -1, true, leaderName + " のパーティに参加しました", "ok");
            }
            case ALREADY_IN_PARTY -> sendSnapshot(player, -1, true, "既にパーティに参加しています", "warn");
            case INVITE_NOT_FOUND -> sendSnapshot(player, -1, true, "有効な招待が見つかりません", "warn");
            case PARTY_FULL -> sendSnapshot(player, -1, true, "パーティが満員です", "warn");
            case NOT_IN_PARTY -> sendSnapshot(player, -1, true, "そのプレイヤーはパーティを開いていません", "warn");
            default -> sendSnapshot(player, -1, true, "パーティ参加に失敗しました", "warn");
        }
    }

    private void handlePartyKick(Player player, String rawTarget) {
        UUID uuid = player.getUniqueId();
        RaidParty party = lobbyService.partyOf(uuid);
        if (party == null) {
            sendSnapshot(player, -1, true, "パーティに参加していません", "warn");
            return;
        }
        UUID targetId = parseUuidOrNull(rawTarget);
        if (targetId == null && rawTarget != null && !rawTarget.isBlank()) {
            for (UUID memberId : party.members()) {
                if (RaidLobbyService.resolvePlayerName(memberId).equalsIgnoreCase(rawTarget.trim())) {
                    targetId = memberId;
                    break;
                }
            }
        }
        if (targetId == null) {
            sendSnapshot(player, -1, true, "対象メンバーが見つかりません", "warn");
            return;
        }
        RaidLobbyService.ActionOutcome outcome = lobbyService.kickMember(uuid, targetId);
        switch (outcome) {
            case SUCCESS -> {
                Player kicked = Bukkit.getPlayer(targetId);
                if (kicked != null && kicked.isOnline()) {
                    kicked.sendMessage("§cパーティからキックされました。");
                }
                sendSnapshot(
                        player,
                        -1,
                        true,
                        RaidLobbyService.resolvePlayerName(targetId) + " をキックしました",
                        "info");
            }
            case NOT_LEADER -> sendSnapshot(player, -1, true, "パーティリーダーのみキックできます", "warn");
            case CANNOT_TARGET_SELF -> sendSnapshot(player, -1, true, "自分自身はキックできません", "warn");
            case TARGET_NOT_IN_PARTY -> sendSnapshot(player, -1, true, "対象はパーティメンバーではありません", "warn");
            default -> sendSnapshot(player, -1, true, "キックに失敗しました", "warn");
        }
    }

    private void handleSellArtifacts(Player player) {
        UUID uuid = player.getUniqueId();
        if (exchangeService == null) {
            sendSnapshot(player, -1, true, "換金サービスが利用できません", "danger");
            return;
        }
        if (exchangeService.isInFlight(uuid)) {
            sendSnapshot(player, -1, true, "換金処理中です…しばらくお待ちください", "warn");
            return;
        }
        RaidArtifactExchangeService.AppraisalSummary summary =
                exchangeService.summarizeCarriedExtracted(player);
        if (summary.itemCount() <= 0 || summary.totalMinor() <= 0L) {
            sendSnapshot(player, -1, true, "換金可能な脱出済み鑑定お宝を所持していません", "warn");
            return;
        }
        exchangeService.exchangeAllExtracted(
                player,
                () -> {
                    refreshBalanceAsync(uuid);
                    RaidArtifactExchangeService.AppraisalSummary after =
                            player.isOnline()
                                    ? exchangeService.summarizeCarriedExtracted(player)
                                    : summary;
                    if (after.itemCount() == 0) {
                        refreshIfOpen(uuid, "鑑定お宝を一括換金しました", "ok");
                    } else {
                        refreshIfOpen(uuid, "換金処理が完了しました（チャットログ確認）", "info");
                    }
                });
        if (exchangeService.isInFlight(uuid)) {
            sendSnapshot(player, -1, true, "鑑定お宝の換金を開始しました…", "info");
        }
    }

    private void handleOpRebuild(Player player, String rawSeed) {
        if (runService.isRunActiveOrStarting()) {
            sendSnapshot(player, -1, true, "レイド進行中は再生成できません。先に強制終了してください", "danger");
            return;
        }
        Long requestedSeed = null;
        if (rawSeed != null && !rawSeed.isBlank()) {
            try {
                requestedSeed = Long.parseLong(rawSeed.trim());
            } catch (NumberFormatException ex) {
                sendSnapshot(player, -1, true, "シードは整数で指定してください", "warn");
                return;
            }
        }
        long seed = worldService.rebuildAsync(requestedSeed, player.getUniqueId());
        sendSnapshot(player, -1, true, "マップ再生成を開始しました (seed=" + seed + ")", "ok");
    }

    private void handleOpResetCooldown(Player player, String rawTarget) {
        if (statsStore == null) {
            sendSnapshot(player, -1, true, "戦績ストアが利用できません", "danger");
            return;
        }
        // B-271 (CB210): a degraded stats ledger refuses the reset; show failure, never success.
        if (statsStore.isDegraded()) {
            sendSnapshot(player, -1, true, "戦績ストアが異常なためクールダウンをリセットできません", "danger");
            return;
        }
        String targetName = (rawTarget == null || rawTarget.isBlank()) ? player.getName() : rawTarget.trim();
        Player online = resolveOnlinePlayer(targetName);
        UUID targetId = online != null ? online.getUniqueId() : statsStore.findUuidByLastName(targetName);
        String resolvedName = online != null ? online.getName() : targetName;
        if (targetId == null && Bukkit.getServer() != null) {
            OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(targetName);
            if (cached != null) {
                targetId = cached.getUniqueId();
                if (cached.getName() != null && !cached.getName().isBlank()) {
                    resolvedName = cached.getName();
                }
            }
        }
        if (targetId == null) {
            sendSnapshot(player, -1, true, "プレイヤーが見つかりません: " + targetName, "warn");
            return;
        }
        boolean cleared = statsStore.clearCooldowns(targetId);
        // §8.4: success snapshot only when the save succeeded; a failed save write-holds
        // the store (isDegraded) and takes the failure branch instead.
        if (!cleared && statsStore.isDegraded()) {
            sendSnapshot(player, -1, true, "戦績ストアが異常なためクールダウンをリセットできません", "danger");
            return;
        }
        if (cleared) {
            if (online != null && online.isOnline() && !targetId.equals(player.getUniqueId())) {
                online.sendMessage("§a[Raid] 管理者によりレイド入場クールダウンがリセットされました。");
                if (lobbyGui != null) {
                    lobbyGui.refreshIfViewing(targetId);
                }
                refreshIfOpen(targetId, "管理者によりクールダウンがリセットされました", "info");
            }
            sendSnapshot(player, -1, true, resolvedName + " のクールダウンをリセットしました", "ok");
        } else {
            sendSnapshot(player, -1, true, resolvedName + " にリセット対象のクールダウンはありません", "info");
        }
    }

    private void tickOpenViewers() {
        if (openViewers.isEmpty() || Bukkit.getServer() == null) {
            return;
        }
        for (UUID uuid : List.copyOf(openViewers)) {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null || !player.isOnline()) {
                cleanupPlayer(uuid);
                continue;
            }
            if (isInRaidOrActive(player)) {
                openViewers.remove(uuid);
                sendSnapshot(player, -1, false, "レイドへ移動したため専用UIを閉じました", "warn");
                continue;
            }
            sendSnapshot(player, -1, true, "", "info");
        }
    }

    private void refreshBalanceAsync(UUID uuid) {
        if (entryBillingService == null || uuid == null) {
            return;
        }
        CompletableFuture<Long> fut = entryBillingService.fetchBalanceMinorAsync(uuid);
        if (fut == null) {
            return;
        }
        fut.whenComplete(
                (bal, err) -> {
                    long safeBal = (err == null && bal != null && bal >= 0L) ? bal : -1L;
                    Runnable apply =
                            () -> {
                                if (!plugin.isEnabled()) {
                                    return;
                                }
                                cachedBalanceMinor.put(uuid, safeBal);
                                if (openViewers.contains(uuid)) {
                                    refreshIfOpen(uuid);
                                }
                            };
                    if (Bukkit.getServer() == null) {
                        return;
                    }
                    if (!Bukkit.isPrimaryThread()) {
                        if (plugin.isEnabled() && Bukkit.getScheduler() != null) {
                            Bukkit.getScheduler().runTask(plugin, apply);
                        }
                        return;
                    }
                    apply.run();
                });
    }

    private void sendSnapshot(
            Player player, int initialTab, boolean open, String notice, String noticeTone) {
        if (player == null || !player.isOnline()) {
            return;
        }
        try {
            Snapshot snapshot = buildSnapshot(player, initialTab, open, notice, noticeTone);
            byte[] payload = RaidUiWireCodec.encodeSnapshotS2C(snapshot);
            player.sendPluginMessage(plugin, RaidUiWireCodec.S2C_CHANNEL, payload);
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.FINE, "raid_ui_s2c send skipped for " + player.getName(), ex);
        }
    }

    Snapshot buildSnapshot(
            Player player, int initialTab, boolean open, String notice, String noticeTone) {
        UUID uuid = player.getUniqueId();
        long nowMs = System.currentTimeMillis();
        boolean isAdmin = player.hasPermission("fugu.raid.admin");
        boolean inRaidWorld = isInRaidOrActive(player);
        long seq = seqByPlayer.computeIfAbsent(uuid, k -> new AtomicLong()).incrementAndGet();
        long balanceMinor = cachedBalanceMinor.getOrDefault(uuid, -1L);
        long minorPerCoin = Math.max(1L, config.minorPerCoin());

        RaidStatsStore.PlayerStats ps =
                statsStore != null
                        ? statsStore.snapshot(uuid)
                        : new RaidStatsStore.PlayerStats(uuid);
        String rankName = ps.rank().displayName();

        RaidRunState runState = runService.state();
        boolean runBusy = runService.isBusy();
        String activeRunId = runService.activeRunId() == null ? "" : runService.activeRunId();
        RaidTier activeTier = runService.activeTier();
        String activeRunTier = activeTier == null ? "" : activeTier.name();
        String activeRunTierName = activeTier == null ? "" : activeTier.displayName();
        long activeRunRemainingSec = runService.remainingSeconds();
        int activeRunParticipants = runService.participantCount();
        boolean canJoinActiveRun =
                runState == RaidRunState.ACTIVE
                        && !runService.hasParticipated(uuid)
                        && !inRaidWorld;
        boolean canCancelWait = runService.isPendingStarter(uuid);

        RaidTier selected = lobbyService.preferredTier(uuid);
        List<TierInfo> tiers = new ArrayList<>(RaidTier.values().length);
        for (RaidTier t : RaidTier.values()) {
            long cdRem =
                    statsStore != null ? statsStore.cooldownRemainingSeconds(uuid, t, nowMs) : 0L;
            tiers.add(
                    new TierInfo(
                            t.name(),
                            t.displayName(),
                            t.floors(),
                            t.durationSeconds(),
                            t.entryCostCoins(),
                            t.cooldownSeconds(),
                            cdRem,
                            t.hasMutator(),
                            t.bossName(),
                            t.expectedTreasureMin(),
                            t.expectedTreasureMax(),
                            ps.fastestClearSec(t)));
        }

        RaidParty party = lobbyService.partyOf(uuid);
        boolean inParty = party != null;
        boolean isPartyLeader = party != null && party.isLeader(uuid);
        boolean partyAllReady = party != null && party.isAllReady();
        List<PartyMemberInfo> partyMembers = new ArrayList<>();
        if (party != null) {
            for (UUID memberId : party.members()) {
                Player onlinePlayer = Bukkit.getServer() != null ? Bukkit.getPlayer(memberId) : null;
                boolean online = onlinePlayer != null && onlinePlayer.isOnline();
                String name = online ? onlinePlayer.getName() : RaidLobbyService.resolvePlayerName(memberId);
                partyMembers.add(
                        new PartyMemberInfo(
                                memberId.toString(),
                                name,
                                party.isLeader(memberId),
                                party.isReady(memberId),
                                online));
            }
        }

        List<IncomingInviteInfo> incomingInvites = new ArrayList<>();
        for (RaidLobbyService.PendingInvite inv : lobbyService.incomingInvitesFor(uuid)) {
            incomingInvites.add(
                    new IncomingInviteInfo(
                            inv.leaderId().toString(),
                            inv.leaderName(),
                            inv.tier() != null
                                    ? inv.tier().displayName()
                                    : RaidTier.TIER_1.displayName(),
                            inv.memberCount(),
                            inv.maxMembers(),
                            inv.expiresInSeconds()));
        }

        List<OnlineCandidateInfo> onlineCandidates = new ArrayList<>();
        if (Bukkit.getServer() != null) {
            List<Player> sortedOnline = new ArrayList<>(Bukkit.getOnlinePlayers());
            sortedOnline.sort(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER));
            for (Player cand : sortedOnline) {
                if (cand == null || !cand.isOnline()) {
                    continue;
                }
                UUID candId = cand.getUniqueId();
                if (candId.equals(uuid)
                        || lobbyService.partyOf(candId) != null
                        || isInRaidOrActive(cand)) {
                    continue;
                }
                boolean alreadyInvited = isPartyLeader && lobbyService.isInvited(uuid, candId);
                onlineCandidates.add(
                        new OnlineCandidateInfo(candId.toString(), cand.getName(), alreadyInvited));
                if (onlineCandidates.size() >= RaidUiWireCodec.MAX_CANDIDATES) {
                    break;
                }
            }
        }

        RaidArtifactExchangeService.AppraisalSummary summary =
                exchangeService != null
                        ? exchangeService.summarizeCarriedExtracted(player)
                        : new RaidArtifactExchangeService.AppraisalSummary(0, 0L, 0L);
        boolean exchangeInFlight = exchangeService != null && exchangeService.isInFlight(uuid);

        PlayerStatsInfo statsInfo =
                new PlayerStatsInfo(
                        ps.runsStarted(),
                        ps.extractions(),
                        ps.deaths(),
                        ps.timeouts(),
                        ps.bossKills(),
                        ps.totalLootCoins(),
                        ps.bestRunCoins());

        List<RankingRowInfo> topExtractions =
                toRankingRows(statsStore != null ? statsStore.topByExtractions(5) : List.of());
        List<RankingRowInfo> topBestRunCoins =
                toRankingRows(statsStore != null ? statsStore.topByBestRunCoins(5) : List.of());
        List<RankingRowInfo> topBossKills =
                toRankingRows(statsStore != null ? statsStore.topByBossKills(5) : List.of());

        String adminMetricsLine = isAdmin ? worldService.metricsLine() : "";
        String adminStatusLine = isAdmin ? buildAdminStatusLine() : "";
        List<String> adminParticipants =
                isAdmin
                        ? runService.activeParticipants().stream()
                                .map(RaidLobbyService::resolvePlayerName)
                                .toList()
                        : List.of();

        return new Snapshot(
                open,
                seq,
                initialTab,
                isAdmin,
                balanceMinor,
                minorPerCoin,
                rankName,
                inRaidWorld,
                runState.name(),
                runBusy,
                activeRunId,
                activeRunTier,
                activeRunTierName,
                activeRunRemainingSec,
                activeRunParticipants,
                canJoinActiveRun,
                canCancelWait,
                selected.name(),
                tiers,
                inParty,
                isPartyLeader,
                partyAllReady,
                RaidParty.MAX_MEMBERS,
                partyMembers,
                incomingInvites,
                onlineCandidates,
                summary.itemCount(),
                summary.totalCoins(),
                exchangeInFlight,
                statsInfo,
                topExtractions,
                topBestRunCoins,
                topBossKills,
                adminMetricsLine,
                adminStatusLine,
                adminParticipants,
                notice,
                noticeTone);
    }

    private String buildAdminStatusLine() {
        String statusLine = worldService.status();
        if (!statusLine.contains("templates=")) {
            int aliveMobs = mobService != null ? mobService.aliveCount() : worldService.aliveMobCount();
            statusLine =
                    statusLine
                            + " "
                            + RaidCommand.formatP5StatusSuffix(
                                    worldService.uniqueTemplateCount(),
                                    aliveMobs,
                                    worldService.plannedMobCount());
        }
        return statusLine;
    }

    private static List<RankingRowInfo> toRankingRows(List<RaidStatsStore.RankingEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        List<RankingRowInfo> out = new ArrayList<>(entries.size());
        for (RaidStatsStore.RankingEntry entry : entries) {
            out.add(
                    new RankingRowInfo(
                            entry.name(),
                            entry.score(),
                            entry.rank() != null
                                    ? entry.rank().displayName()
                                    : RaidRank.APPRENTICE.displayName()));
        }
        return List.copyOf(out);
    }

    private boolean isInRaidOrActive(Player player) {
        return player != null
                && (worldService.isInRaid(player)
                        || runService.isActiveParticipant(player.getUniqueId()));
    }

    private void cleanupPlayer(UUID uuid) {
        if (uuid == null) {
            return;
        }
        openViewers.remove(uuid);
        seqByPlayer.remove(uuid);
        cachedBalanceMinor.remove(uuid);
        lastActionMs.remove(uuid);
    }

    private static Player resolveOnlinePlayer(String nameOrUuid) {
        if (Bukkit.getServer() == null || nameOrUuid == null || nameOrUuid.isBlank()) {
            return null;
        }
        String trimmed = nameOrUuid.trim();
        UUID id = parseUuidOrNull(trimmed);
        if (id != null) {
            return Bukkit.getPlayer(id);
        }
        Player exact = Bukkit.getPlayerExact(trimmed);
        return exact != null ? exact : Bukkit.getPlayer(trimmed);
    }

    private static UUID parseUuidOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
