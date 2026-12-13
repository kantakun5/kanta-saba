package dev.fugu.lounge.roulette;

import dev.fugu.lounge.LoungeInstallationManager;
import dev.fugu.lounge.LoungeMenuGui;
import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.LoungeParticipationRegistry.GameKind;
import dev.fugu.lounge.LoungeTexts;
import dev.fugu.lounge.companion.LoungeCompanionBridge;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.roulette.RouletteManager.TableRuntime;
import dev.fugu.lounge.roulette.RouletteTableEngine.ActionResult;
import dev.fugu.lounge.roulette.RouletteWireCodec.WireAction;
import dev.fugu.lounge.roulette.RouletteWireCodec.WireSnapshot;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Server-side Companion bridge over {@code fugu:lounge_roulette_s2c} ({@code FLR1} v1)
 * and {@code fugu:lounge_roulette_c2s} ({@code FLC1} v1).
 */
public final class RouletteCompanionBridge implements PluginMessageListener, Listener {
    private static final long ACTION_COOLDOWN_MS = 35L;
    private static final double MAX_INTERACT_DISTANCE = 8.0;

    private final JavaPlugin plugin;
    private final LoungeInstallationManager installationManager;
    private final RouletteManager rouletteManager;
    private final LoungeMenuGui menuGui;
    private volatile LoungeCompanionBridge launcherBridge;

    private final Set<UUID> companionPlayers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, String> openInstallByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastActionAtMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> uiGenerationByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Long> openBaseGenerationByPlayer = new ConcurrentHashMap<>();
    private volatile LoungeParticipationRegistry participationRegistry;

    public RouletteCompanionBridge(
            JavaPlugin plugin,
            LoungeInstallationManager installationManager,
            RouletteManager rouletteManager,
            LoungeMenuGui menuGui,
            LoungeCompanionBridge launcherBridge) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.installationManager = Objects.requireNonNull(installationManager, "installationManager");
        this.rouletteManager = Objects.requireNonNull(rouletteManager, "rouletteManager");
        this.menuGui = Objects.requireNonNull(menuGui, "menuGui");
        this.launcherBridge = launcherBridge;
    }

    public void setLauncherBridge(LoungeCompanionBridge launcherBridge) {
        this.launcherBridge = launcherBridge;
    }

    /** Test-only constructor (same package): messaging/plugin dependencies stay unused. */
    RouletteCompanionBridge(
            LoungeInstallationManager installationManager,
            RouletteManager rouletteManager,
            LoungeMenuGui menuGui) {
        this.plugin = null;
        this.installationManager = installationManager;
        this.rouletteManager = rouletteManager;
        this.menuGui = menuGui;
        this.launcherBridge = null;
    }

    public void setParticipationRegistry(LoungeParticipationRegistry registry) {
        this.participationRegistry = registry;
    }

    /** Pure push decision: only push open snapshots when the record exists and entry is allowed. */
    public static boolean shouldPushViewerSnapshot(boolean recPresent, boolean tableEntryAllowed) {
        return recPresent && tableEntryAllowed;
    }

    /** Pure close decision: a CLOSE for a superseded install (stale screen generation) is ignored. */
    public static boolean shouldCloseSubscription(String currentInstallId, String actionInstallId) {
        return actionInstallId == null || actionInstallId.isEmpty()
                || actionInstallId.equals(currentInstallId);
    }

    /**
     * Client CLOSE acceptance: install must match the currently open table (empty install ids
     * never force-close) and the action generation must be at least the generation captured
     * when the current screen was opened, so a delayed CLOSE from a previous screen of the
     * same table cannot kill the new subscription. Same-screen 1-RTT races are tolerated.
     */
    public static boolean shouldAcceptClose(
            String currentInstallId, String actionInstallId, long actionGeneration, long openBaseGeneration) {
        if (actionInstallId == null || actionInstallId.isEmpty()) {
            return false;
        }
        if (!actionInstallId.equals(currentInstallId)) {
            return false;
        }
        return actionGeneration >= openBaseGeneration;
    }

    /**
     * Handles a client CLOSE: ends only the matching UI subscription generation.
     * Returns true when the subscription was actually closed.
     */
    boolean handleCloseAction(UUID pid, String installId, long generation) {
        String current = openInstallByPlayer.get(pid);
        long base = openBaseGenerationByPlayer.getOrDefault(pid, 0L);
        if (!shouldAcceptClose(current, installId, generation, base)) {
            return false;
        }
        openInstallByPlayer.remove(pid);
        openBaseGenerationByPlayer.remove(pid);
        closeUiGeneration(pid);
        return true;
    }

    private void closeUiGeneration(UUID pid) {
        Long generation = uiGenerationByPlayer.remove(pid);
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry != null && generation != null) {
            registry.closeUi(pid, generation);
        }
    }

    public void register() {
        rouletteManager.setTableUpdateListener(this::pushTableSnapshotToViewers);
        if (Bukkit.getServer() == null) {
            return;
        }
        Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, RouletteWireCodec.S2C_CHANNEL);
        Bukkit.getMessenger().registerIncomingPluginChannel(plugin, RouletteWireCodec.C2S_CHANNEL, this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void unregister() {
        rouletteManager.setTableUpdateListener(null);
        companionPlayers.clear();
        for (UUID pid : Set.copyOf(uiGenerationByPlayer.keySet())) {
            closeUiGeneration(pid);
        }
        openBaseGenerationByPlayer.clear();
        openInstallByPlayer.clear();
        lastActionAtMs.clear();
        if (Bukkit.getServer() == null) {
            return;
        }
        try {
            Bukkit.getMessenger().unregisterOutgoingPluginChannel(plugin, RouletteWireCodec.S2C_CHANNEL);
            Bukkit.getMessenger().unregisterIncomingPluginChannel(plugin, RouletteWireCodec.C2S_CHANNEL, this);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "lounge roulette channel unregister skipped", ex);
        }
        HandlerList.unregisterAll(this);
    }

    public boolean hasRouletteCompanion(Player player) {
        if (player == null) {
            return false;
        }
        UUID id = player.getUniqueId();
        if (companionPlayers.contains(id)
                || player.getListeningPluginChannels().contains(RouletteWireCodec.S2C_CHANNEL)) {
            return true;
        }
        return launcherBridge != null && launcherBridge.hasCompanion(player);
    }

    public boolean openForPlayer(Player player, InstallationRecord rec) {
        if (player == null || !player.isOnline() || rec == null || rec.type() != LoungeType.ROULETTE_TABLE) {
            return false;
        }
        if (!hasRouletteCompanion(player)) {
            return false;
        }
        if (launcherBridge != null && launcherBridge.isClassicMode(player.getUniqueId())) {
            return false;
        }
        if (!rouletteManager.isTableEntryAllowed(player, rec)) {
            return false;
        }
        WireSnapshot snap = rouletteManager.buildSnapshotForViewer(rec, player, "", "OPEN");
        openInstallByPlayer.put(player.getUniqueId(), rec.id());
        // Base generation is the banner sequence of the snapshot actually sent to this client:
        // its CLOSE echoes the latest statusBannerSeq, so reopening (newer snap) always raises the base.
        openBaseGenerationByPlayer.put(player.getUniqueId(), (long) snap.statusBannerSeq());
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry != null) {
            var subscription = registry.subscribeUi(player.getUniqueId(), GameKind.ROULETTE, rec.id());
            uiGenerationByPlayer.put(player.getUniqueId(), subscription.generation());
        }
        sendSnapshot(player, snap);
        return true;
    }

    public void sendCloseSnapshot(Player player, String installId) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID pid = player.getUniqueId();
        String open = openInstallByPlayer.get(pid);
        if (shouldCloseSubscription(open, installId)) {
            openInstallByPlayer.remove(pid);
            openBaseGenerationByPlayer.remove(pid);
            closeUiGeneration(pid);
        }
        sendSnapshot(player, WireSnapshot.closed(installId));
    }

    public void pushTableSnapshotToViewers(String installId) {
        if (installId == null || Bukkit.getServer() == null) {
            return;
        }
        InstallationRecord rec = installationManager.get(installId).orElse(null);
        TableRuntime rt = rouletteManager.runtimeForInstall(installId).orElse(null);
        Set<UUID> targets = new HashSet<>();
        for (Map.Entry<UUID, String> e : openInstallByPlayer.entrySet()) {
            if (installId.equals(e.getValue())) {
                targets.add(e.getKey());
            }
        }
        if (rt != null) {
            for (RouletteTableEngine.PlayerSeat seat : rt.engine().seats()) {
                if (installId.equals(openInstallByPlayer.get(seat.playerId()))) {
                    targets.add(seat.playerId());
                }
            }
        }
        for (UUID pid : targets) {
            Player p = Bukkit.getPlayer(pid);
            if (p == null || !p.isOnline() || !hasRouletteCompanion(p)) {
                continue;
            }
            if (rec == null) {
                sendCloseSnapshot(p, installId);
            } else if (!shouldPushViewerSnapshot(true, rouletteManager.isTableEntryAllowed(p, rec))) {
                // Player left the table's world/range (e.g. moved to the Nether):
                // never re-push an open snapshot that would resurrect the screen.
                sendCloseSnapshot(p, installId);
            } else {
                WireSnapshot snap = rouletteManager.buildSnapshotForViewer(rec, p, "", "");
                sendSnapshot(p, snap);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChannelRegister(PlayerRegisterChannelEvent event) {
        if (event == null) {
            return;
        }
        String ch = event.getChannel();
        if (RouletteWireCodec.S2C_CHANNEL.equals(ch) || RouletteWireCodec.C2S_CHANNEL.equals(ch)) {
            companionPlayers.add(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        if (event != null) {
            handlePlayerChangedWorld(event.getPlayer());
        }
    }

    void handlePlayerChangedWorld(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        String openId = openInstallByPlayer.get(player.getUniqueId());
        if (openId != null && !openId.isEmpty()) {
            sendCloseSnapshot(player, openId);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event != null) {
            UUID pid = event.getPlayer().getUniqueId();
            companionPlayers.remove(pid);
            openInstallByPlayer.remove(pid);
            openBaseGenerationByPlayer.remove(pid);
            lastActionAtMs.remove(pid);
            closeUiGeneration(pid);
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!RouletteWireCodec.C2S_CHANNEL.equals(channel) || player == null || !player.isOnline()) {
            return;
        }
        final WireAction action;
        try {
            action = RouletteWireCodec.decodeActionC2S(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().log(Level.FINE, "bad lounge_roulette_c2s from " + player.getName(), ex);
            return;
        }
        if (!action.isValid()) {
            return;
        }
        UUID pid = player.getUniqueId();
        companionPlayers.add(pid);

        long now = System.currentTimeMillis();
        Long prev = lastActionAtMs.get(pid);
        if (prev != null && (now - prev) < ACTION_COOLDOWN_MS && !RouletteWireCodec.ACT_CLOSE.equals(action.actionType())) {
            return;
        }
        lastActionAtMs.put(pid, now);

        if (Bukkit.getServer() == null || Bukkit.isPrimaryThread()) {
            dispatchAction(player, action);
        } else if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, () -> dispatchAction(player, action));
        }
    }

    private void dispatchAction(Player player, WireAction action) {
        if (!player.isOnline()) {
            return;
        }
        UUID pid = player.getUniqueId();
        String type = action.actionType();

        if (RouletteWireCodec.ACT_CLOSE.equals(type)) {
            // Screen close ends only this UI subscription generation; it never unseats the
            // player or refunds a locked bet, and a stale generation's CLOSE is ignored.
            handleCloseAction(pid, action.installId(), action.longArg());
            return;
        }

        InstallationRecord rec = installationManager.get(action.installId()).orElse(null);
        if (rec == null || rec.type() != LoungeType.ROULETTE_TABLE) {
            sendCloseSnapshot(player, action.installId());
            return;
        }

        boolean seatedHere = rec.id().equals(rouletteManager.activeInstallIdForPlayer(pid));
        boolean closeOrLeave = RouletteWireCodec.ACT_LEAVE_TABLE.equals(type);
        if (!closeOrLeave && !rouletteManager.isTableEntryAllowed(player, rec)) {
            LoungeTexts.sendWarn(player, "テーブルに近づいてください（12m以内・同じワールド）");
            sendCloseSnapshot(player, rec.id());
            return;
        }
        if (!seatedHere && !isWithinDistance(player, rec, MAX_INTERACT_DISTANCE)) {
            LoungeTexts.sendWarn(player, "テーブルから離れすぎています (8m 以内で操作してください)。");
            sendCloseSnapshot(player, rec.id());
            return;
        }

        openInstallByPlayer.put(pid, rec.id());
        openBaseGenerationByPlayer.computeIfAbsent(
                pid, ignored -> (long) rouletteManager.currentBannerSeq(pid));

        ActionResult res = null;
        switch (type) {
            case RouletteWireCodec.ACT_PLACE_BET -> {
                if (!seatedHere) {
                    ActionResult seatRes = rouletteManager.seatOrOpen(player, rec, true);
                    if (!seatRes.ok()) {
                        res = seatRes;
                        break;
                    }
                }
                res = rouletteManager.placeBet(player, rec.id(), action.strArg(), action.longArg());
            }
            case RouletteWireCodec.ACT_REMOVE_BET ->
                    res = rouletteManager.removeBet(player, rec.id(), action.strArg(), action.longArg());
            case RouletteWireCodec.ACT_UNDO_BET -> res = rouletteManager.undoBet(player, rec.id());
            case RouletteWireCodec.ACT_CLEAR_BETS -> res = rouletteManager.clearBets(player, rec.id());
            case RouletteWireCodec.ACT_REBET -> res = rouletteManager.rebet(player, rec.id());
            case RouletteWireCodec.ACT_DOUBLE_BETS -> res = rouletteManager.doubleBets(player, rec.id());
            case RouletteWireCodec.ACT_SET_MODE ->
                    res = rouletteManager.setMode(player, rec.id(), action.intArg() != 0);
            case RouletteWireCodec.ACT_RESET_PRACTICE_CHIPS ->
                    res = rouletteManager.resetPracticeChips(player, rec.id());
            case RouletteWireCodec.ACT_SPIN -> res = rouletteManager.spin(player, rec.id());
            case RouletteWireCodec.ACT_OPEN_LAUNCHER -> {
                sendCloseSnapshot(player, rec.id());
                if (launcherBridge != null) {
                    launcherBridge.openLauncherOnlyForPlayer(player, rec);
                }
                return;
            }
            case RouletteWireCodec.ACT_OPEN_CLASSIC -> {
                sendCloseSnapshot(player, rec.id());
                menuGui.openForInstallation(player, rec);
                return;
            }
            case RouletteWireCodec.ACT_LEAVE_TABLE -> {
                res = rouletteManager.unseatPlayer(player, rec.id());
                if (res.ok() && !"UNSEAT_DEFERRED".equals(res.eventKind())) {
                    sendCloseSnapshot(player, rec.id());
                    return;
                }
            }
            default -> {}
        }

        if (res != null && !res.ok()) {
            WireSnapshot errSnap = rouletteManager.buildSnapshotForViewer(
                    rec, player, res.messageJp(), res.eventKind());
            sendSnapshot(player, errSnap);
        }
    }

    private void sendSnapshot(Player player, WireSnapshot snapshot) {
        if (player == null || !player.isOnline()) {
            return;
        }
        try {
            byte[] payload = RouletteWireCodec.encodeSnapshotS2C(snapshot);
            player.sendPluginMessage(plugin, RouletteWireCodec.S2C_CHANNEL, payload);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "lounge_roulette_s2c send skipped for " + player.getName(), ex);
        }
    }

    private boolean isWithinDistance(Player player, InstallationRecord rec, double maxDist) {
        if (rouletteManager.isDisallowedWorld(rec.world())) {
            return false;
        }
        Location loc = player.getLocation();
        if (loc.getWorld() == null || !loc.getWorld().getName().equals(rec.world())) {
            return false;
        }
        Vec3 center = LoungeInstallationManager.centerFor(rec);
        double dx = loc.getX() - center.x();
        double dy = loc.getY() - center.y();
        double dz = loc.getZ() - center.z();
        return dx * dx + dy * dy + dz * dz <= maxDist * maxDist;
    }
}
