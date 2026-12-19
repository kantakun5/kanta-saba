package dev.fugu.playerux.onboarding;

import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.playerux.PluginTasks;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Bukkit wiring for onboarding: channel registration, 1s main-thread combat polling, 5s async
 * trader polling, join/channel snapshot + welcome-offer delivery, pending-toast resend and the
 * 6h+ return digest. All S2C sends check {@code getListeningPluginChannels()} first.
 */
public final class OnboardingBukkitBridge
        implements Listener, PluginMessageListener, OnboardingPorts.Effects {

    private final JavaPlugin plugin;
    private volatile OnboardingService service;
    private final ReturnDigestService digestService;
    private final OnboardingPorts.TaskPort tasks;
    private final long digestDelayTicks;
    private final InitialSyncGuard initialSyncGuard = new InitialSyncGuard();
    private int combatTaskId = -1;
    private int traderTaskId = -1;

    public OnboardingBukkitBridge(
            JavaPlugin plugin,
            OnboardingService service,
            ReturnDigestService digestService,
            OnboardingPorts.TaskPort tasks,
            long digestDelayTicks) {
        this.plugin = plugin;
        this.service = service;
        this.digestService = digestService;
        this.tasks = tasks;
        this.digestDelayTicks = Math.max(0L, digestDelayTicks);
    }

    /** The service needs this bridge as its Effects port and vice versa; bound once at wiring. */
    public void bind(OnboardingService service) {
        this.service = service;
    }

    public void start() {
        var messenger = plugin.getServer().getMessenger();
        messenger.registerOutgoingPluginChannel(plugin, OnboardingWireCodec.S2C_CHANNEL);
        messenger.registerIncomingPluginChannel(plugin, OnboardingWireCodec.C2S_CHANNEL, this);
        if (plugin.isEnabled()) {
            combatTaskId =
                    Bukkit.getScheduler().runTaskTimer(plugin, this::pollCombatTick, 20L, 20L).getTaskId();
            traderTaskId =
                    Bukkit.getScheduler()
                            .runTaskTimerAsynchronously(plugin, this::traderTick, 100L, 100L)
                            .getTaskId();
        }
        if (service != null) {
            service.resumePendingRewards();
            // Players already online at enable time (e.g. /reload) get entries + announcements.
            for (Player online : Bukkit.getOnlinePlayers()) {
                service.ensurePlayer(online.getUniqueId(), online.hasPlayedBefore());
                service.onPlayerOnline(online.getUniqueId());
                sendInitialSync(online);
            }
        }
    }

    public void stop() {
        if (combatTaskId >= 0) {
            Bukkit.getScheduler().cancelTask(combatTaskId);
            combatTaskId = -1;
        }
        if (traderTaskId >= 0) {
            Bukkit.getScheduler().cancelTask(traderTaskId);
            traderTaskId = -1;
        }
        var messenger = plugin.getServer().getMessenger();
        messenger.unregisterOutgoingPluginChannel(plugin, OnboardingWireCodec.S2C_CHANNEL);
        messenger.unregisterIncomingPluginChannel(plugin, OnboardingWireCodec.C2S_CHANNEL, this);
    }

    private void pollCombatTick() {
        if (!plugin.isEnabled()) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            service.pollCombat(player.getUniqueId());
        }
    }

    private void traderTick() {
        if (!plugin.isEnabled()) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            service.checkTraderAsync(player.getUniqueId());
        }
    }

    // ------------------------------------------------------------------ events

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID playerId = player.getUniqueId();
        service.ensurePlayer(playerId, player.hasPlayedBefore());
        service.onPlayerOnline(playerId);
        PluginTasks.runLater(
                plugin,
                () -> {
                    Player online = Bukkit.getPlayer(playerId);
                    if (online != null && online.isOnline()) {
                        sendInitialSync(online);
                    }
                },
                20L);
        if (digestService != null && digestService.isLongAbsence(playerId)) {
            PluginTasks.runLater(
                    plugin, () -> runReturnDigest(playerId), Math.max(1L, digestDelayTicks));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRegisterChannel(PlayerRegisterChannelEvent event) {
        if (!OnboardingWireCodec.S2C_CHANNEL.equals(event.getChannel())) {
            return;
        }
        // The channel is ready now: deliver any pending announcement halves (the S2C
        // celebrate may have been waiting since join), then run the one-shot initial sync.
        if (service != null) {
            service.deliverPendingAnnouncements(event.getPlayer().getUniqueId());
        }
        sendInitialSync(event.getPlayer());
    }

    /**
     * One-shot initial sync per session: SNAPSHOT (+WELCOME_OFFER auto when pending) +
     * pending-toast resend. The channel-registration path and the join+20tick fallback both
     * call this; the guard makes whichever loses the race a no-op instead of a duplicate.
     */
    boolean sendInitialSync(Player player) {
        if (player == null || service == null) {
            return false;
        }
        // Announcements first, independent of the sync guard/listening state: the chat halves
        // can land before channel registration, the S2C half delivers once registered.
        service.deliverPendingAnnouncements(player.getUniqueId());
        if (!listening(player)) {
            return false;
        }
        if (!initialSyncGuard.tryMark(player.getUniqueId())) {
            return false;
        }
        sendSnapshotNow(player);
        service
                .store()
                .get(player.getUniqueId())
                .ifPresent(
                        state -> {
                            if (state.welcomeState() == OnboardingState.WelcomeState.OFFER_PENDING) {
                                sendWelcomeOfferNow(
                                        player, OnboardingWireCodec.WELCOME_REASON_AUTO);
                            }
                        });
        service.resendPendingToast(player.getUniqueId());
        return true;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        service.markLastQuit(playerId, System.currentTimeMillis());
        service.forgetSessionRates(playerId);
        initialSyncGuard.clear(playerId);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!OnboardingWireCodec.C2S_CHANNEL.equals(channel) || player == null) {
            return;
        }
        if (!Bukkit.isPrimaryThread()) {
            byte[] copy = message == null ? new byte[0] : message.clone();
            PluginTasks.runSync(plugin, () -> onPluginMessageReceived(channel, player, copy));
            return;
        }
        if (!player.isOnline()) {
            return;
        }
        OnboardingWireCodec.C2SMessage decoded;
        try {
            decoded = OnboardingWireCodec.decodeC2S(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().log(Level.FINE, "Invalid onboarding_c2s packet dropped", ex);
            return;
        }
        UUID playerId = player.getUniqueId();
        switch (decoded.type()) {
            case OnboardingWireCodec.TYPE_HUB_SHOWN -> {
                // B-287: オンボーディングの完了状態・有効無効に依存せず、ガイドの ch1/menu は
                // HUB_SHOWN 受信そのもので判定する（既存オンボーディング処理は不変）。
                // ガイド記録を先に行う（try/catch 済み）ことで、オンボーディング側で例外が
                // 発生してもガイドの記録が残るようにする。
                markGuideMenuStep(player);
                service.onHubShown(playerId);
            }
            case OnboardingWireCodec.TYPE_WELCOME_SHOWN -> service.onWelcomeShown(playerId);
            case OnboardingWireCodec.TYPE_TOAST_SHOWN -> service.onToastShown(playerId, decoded.toastId());
            case OnboardingWireCodec.TYPE_TOAST_SUPPRESSED ->
                    service.onToastSuppressed(playerId, decoded.toastId());
            default -> {
                // Unreachable: the codec rejects unknown types.
            }
        }
    }

    // ------------------------------------------------------------------ return digest

    private void runReturnDigest(UUID playerId) {
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline() || digestService == null) {
            return;
        }
        // Main-thread facts first, then the (possibly DB-backed) probes run async.
        ReturnDigestService.DigestContext context =
                new ReturnDigestService.DigestContext(
                        commandExists("matome"),
                        player.hasPermission("fugu.matome.use"),
                        commandExists("fugu"),
                        commandExists("fugushop"));
        tasks.async(
                () -> {
                    List<ReturnDigestService.DigestLink> links =
                            digestService.prepareLinks(playerId, context);
                    if (links.isEmpty()) {
                        return;
                    }
                    tasks.sync(
                            () -> {
                                Player online = Bukkit.getPlayer(playerId);
                                if (online == null || !online.isOnline()) {
                                    return;
                                }
                                online.sendMessage(ReturnDigestMessages.build(links));
                                // Consumption can hit synchronous YAML IO in the sign-shop
                                // impl: run it async now that the message is definitely sent.
                                tasks.async(
                                        () ->
                                                digestService.consumeSignShopIfIncluded(
                                                        playerId, links));
                            });
                });
    }

    private void markGuideMenuStep(Player player) {
        try {
            AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH1_MENU);
        } catch (Throwable ignored) {
            // ガイド不在・無効時も HUB_SHOWN の既存処理には影響させない。
        }
    }

    static boolean commandExists(String name) {
        try {
            return Bukkit.getPluginCommand(name) != null;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    // ------------------------------------------------------------------ Effects

    @Override
    public void sendSnapshot(UUID playerId) {
        PluginTasks.runSync(
                plugin,
                () -> {
                    Player player = Bukkit.getPlayer(playerId);
                    if (player != null) {
                        sendSnapshotNow(player);
                    }
                });
    }

    @Override
    public void sendWelcomeOffer(UUID playerId, int reason) {
        PluginTasks.runSync(
                plugin,
                () -> {
                    Player player = Bukkit.getPlayer(playerId);
                    if (player != null) {
                        sendWelcomeOfferNow(player, reason);
                    }
                });
    }

    @Override
    public boolean canSendCelebrate(UUID playerId) {
        Player player = playerId == null ? null : Bukkit.getPlayer(playerId);
        return player != null && listening(player);
    }

    @Override
    public boolean sendCelebrate(UUID playerId, boolean rewardGranted) {
        return callOnMain(
                () -> {
                    Player player = Bukkit.getPlayer(playerId);
                    if (player == null || !listening(player)) {
                        return false;
                    }
                    try {
                        player.sendPluginMessage(
                                plugin,
                                OnboardingWireCodec.S2C_CHANNEL,
                                OnboardingWireCodec.encodeCelebrate(rewardGranted));
                        return true;
                    } catch (RuntimeException ex) {
                        plugin.getLogger().log(Level.FINE, "onboarding CELEBRATE send failed", ex);
                        return false;
                    }
                });
    }

    @Override
    public void sendToastOffer(UUID playerId, int toastId) {
        PluginTasks.runSync(
                plugin,
                () -> {
                    Player player = Bukkit.getPlayer(playerId);
                    if (player == null || !listening(player)) {
                        return;
                    }
                    try {
                        player.sendPluginMessage(
                                plugin,
                                OnboardingWireCodec.S2C_CHANNEL,
                                OnboardingWireCodec.encodeToastOffer(
                                        toastId, FirstActionToasts.text(toastId)));
                    } catch (RuntimeException ex) {
                        plugin.getLogger().log(Level.FINE, "onboarding TOAST_OFFER send failed", ex);
                    }
                });
    }

    @Override
    public boolean say(UUID playerId, String message) {
        return callOnMain(
                () -> {
                    Player player = Bukkit.getPlayer(playerId);
                    if (player == null || !player.isOnline()) {
                        return false;
                    }
                    player.sendMessage(message);
                    return true;
                });
    }

    /**
     * Runs a delivery on the main thread and reports its actual result. On the main thread it
     * executes inline; off-thread callers (async reward/trader paths) block briefly on the
     * sync result so lifetime announcement flags reflect confirmed delivery.
     */
    private boolean callOnMain(java.util.concurrent.Callable<Boolean> delivery) {
        if (Bukkit.isPrimaryThread()) {
            try {
                return Boolean.TRUE.equals(delivery.call());
            } catch (Exception ex) {
                plugin.getLogger().log(Level.FINE, "onboarding delivery failed", ex);
                return false;
            }
        }
        try {
            return Boolean.TRUE.equals(
                    Bukkit.getScheduler()
                            .callSyncMethod(plugin, delivery)
                            .get(5L, java.util.concurrent.TimeUnit.SECONDS));
        } catch (Exception ex) {
            plugin.getLogger().log(Level.FINE, "onboarding sync delivery unavailable", ex);
            return false;
        }
    }

    // ------------------------------------------------------------------ direct sends (main thread)

    void sendSnapshotNow(Player player) {
        if (player == null || service == null || !listening(player)) {
            return;
        }
        try {
            player.sendPluginMessage(
                    plugin,
                    OnboardingWireCodec.S2C_CHANNEL,
                    OnboardingWireCodec.encodeSnapshot(service.snapshotData(player.getUniqueId())));
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "onboarding SNAPSHOT send failed", ex);
        }
    }

    void sendWelcomeOfferNow(Player player, int reason) {
        if (player == null || !listening(player)) {
            return;
        }
        try {
            player.sendPluginMessage(
                    plugin,
                    OnboardingWireCodec.S2C_CHANNEL,
                    OnboardingWireCodec.encodeWelcomeOffer(reason));
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "onboarding WELCOME_OFFER send failed", ex);
        }
    }

    private boolean listening(Player player) {
        return player.isOnline()
                && player.getListeningPluginChannels().contains(OnboardingWireCodec.S2C_CHANNEL);
    }
}
