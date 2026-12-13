package dev.fugu.lounge.lifegame;

import dev.fugu.lounge.LoungeInstallationManager;
import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.LoungeParticipationRegistry.GameKind;
import dev.fugu.lounge.LoungeTexts;
import dev.fugu.lounge.companion.LoungeCompanionBridge;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.lifegame.LifeGameManager.ActionResult;
import dev.fugu.lounge.lifegame.LifeGameManager.TableRuntime;
import dev.fugu.lounge.lifegame.LifeGameWireCodec.WireAction;
import dev.fugu.lounge.lifegame.LifeGameWireCodec.WireSnapshot;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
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
 * Server-side Companion bridge over {@code fugu:lounge_life_s2c} ({@code FLL1} v1)
 * and {@code fugu:lounge_life_c2s} ({@code FLB1} v1).
 */
public final class LifeGameCompanionBridge implements PluginMessageListener, Listener {
    private static final long ACTION_COOLDOWN_MS = 35L;

    private final JavaPlugin plugin;
    private final LoungeInstallationManager installationManager;
    private final LifeGameManager lifeGameManager;
    private volatile LoungeCompanionBridge launcherBridge;
    private volatile LoungeParticipationRegistry participationRegistry;

    private final Set<UUID> companionPlayers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, String> openInstallByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastActionAtMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> uiGenerationByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Long> openBaseGenerationByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> lastSentBoardRevisionByPlayer = new ConcurrentHashMap<>();

    public LifeGameCompanionBridge(
            JavaPlugin plugin,
            LoungeInstallationManager installationManager,
            LifeGameManager lifeGameManager,
            LoungeCompanionBridge launcherBridge) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.installationManager = Objects.requireNonNull(installationManager, "installationManager");
        this.lifeGameManager = Objects.requireNonNull(lifeGameManager, "lifeGameManager");
        this.launcherBridge = launcherBridge;
    }

    /** Test-only constructor (same package). */
    LifeGameCompanionBridge(
            LoungeInstallationManager installationManager,
            LifeGameManager lifeGameManager) {
        this.plugin = null;
        this.installationManager = installationManager;
        this.lifeGameManager = lifeGameManager;
        this.launcherBridge = null;
    }

    public void setLauncherBridge(LoungeCompanionBridge launcherBridge) {
        this.launcherBridge = launcherBridge;
    }

    public void setParticipationRegistry(LoungeParticipationRegistry registry) {
        this.participationRegistry = registry;
    }

    public static boolean shouldPushViewerSnapshot(boolean recPresent, boolean tableEntryAllowed) {
        return recPresent && tableEntryAllowed;
    }

    public static boolean shouldCloseSubscription(String currentInstallId, String actionInstallId) {
        return actionInstallId == null || actionInstallId.isEmpty()
                || actionInstallId.equals(currentInstallId);
    }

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

    boolean handleCloseAction(UUID pid, String installId, long generation) {
        String current = openInstallByPlayer.get(pid);
        long base = openBaseGenerationByPlayer.getOrDefault(pid, 0L);
        if (!shouldAcceptClose(current, installId, generation, base)) {
            return false;
        }
        openInstallByPlayer.remove(pid);
        openBaseGenerationByPlayer.remove(pid);
        lastSentBoardRevisionByPlayer.remove(pid);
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
        lifeGameManager.setTableUpdateListener(this::pushTableSnapshotToViewers);
        if (Bukkit.getServer() == null) {
            return;
        }
        Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, LifeGameWireCodec.S2C_CHANNEL);
        Bukkit.getMessenger().registerIncomingPluginChannel(plugin, LifeGameWireCodec.C2S_CHANNEL, this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void unregister() {
        lifeGameManager.setTableUpdateListener(null);
        companionPlayers.clear();
        for (UUID pid : Set.copyOf(uiGenerationByPlayer.keySet())) {
            closeUiGeneration(pid);
        }
        openBaseGenerationByPlayer.clear();
        openInstallByPlayer.clear();
        lastSentBoardRevisionByPlayer.clear();
        lastActionAtMs.clear();
        if (Bukkit.getServer() == null) {
            return;
        }
        try {
            Bukkit.getMessenger().unregisterOutgoingPluginChannel(plugin, LifeGameWireCodec.S2C_CHANNEL);
            Bukkit.getMessenger().unregisterIncomingPluginChannel(plugin, LifeGameWireCodec.C2S_CHANNEL, this);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "lounge life channel unregister skipped", ex);
        }
        HandlerList.unregisterAll(this);
    }

    public boolean hasLifeGameCompanion(Player player) {
        if (player == null) {
            return false;
        }
        UUID id = player.getUniqueId();
        if (companionPlayers.contains(id)
                || player.getListeningPluginChannels().contains(LifeGameWireCodec.S2C_CHANNEL)) {
            return true;
        }
        return launcherBridge != null && launcherBridge.hasCompanion(player);
    }

    public boolean openForPlayer(Player player, InstallationRecord rec) {
        if (player == null || !player.isOnline() || !lifeGameManager.acceptsTableRecord(rec)) {
            return false;
        }
        if (!hasLifeGameCompanion(player)) {
            return false;
        }
        if (launcherBridge != null && launcherBridge.isClassicMode(player.getUniqueId())) {
            return false;
        }
        if (!lifeGameManager.validateTableAccess(player, rec)) {
            return false;
        }
        UUID pid = player.getUniqueId();
        WireSnapshot snap = lifeGameManager.buildSnapshotForViewer(
                rec, pid, "", "OPEN", true, System.currentTimeMillis());
        openInstallByPlayer.put(pid, rec.id());
        openBaseGenerationByPlayer.put(pid, (long) snap.statusBannerSeq());
        lastSentBoardRevisionByPlayer.put(pid, snap.boardRevision());
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry != null) {
            var subscription = registry.subscribeUi(pid, GameKind.LIFE_GAME, rec.id());
            uiGenerationByPlayer.put(pid, subscription.generation());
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
            lastSentBoardRevisionByPlayer.remove(pid);
            closeUiGeneration(pid);
        }
        sendSnapshot(player, WireSnapshot.closed(installId));
    }

    public void pushTableSnapshotToViewers(String installId) {
        if (installId == null) {
            return;
        }
        InstallationRecord rec = installationManager == null
                ? lifeGameManager.runtimeForInstall(installId).map(TableRuntime::record).orElse(null)
                : installationManager.get(installId).orElse(null);
        if (rec == null) {
            rec = lifeGameManager.runtimeForInstall(installId).map(TableRuntime::record).orElse(null);
        }
        Set<UUID> targets = new HashSet<>();
        for (Map.Entry<UUID, String> e : openInstallByPlayer.entrySet()) {
            if (installId.equals(e.getValue())) {
                targets.add(e.getKey());
            }
        }
        if (targets.isEmpty() || Bukkit.getServer() == null) {
            return;
        }
        for (UUID pid : targets) {
            Player p = Bukkit.getPlayer(pid);
            if (p == null || !p.isOnline() || !hasLifeGameCompanion(p)) {
                continue;
            }
            pushSnapshotToResolvedPlayer(p, rec, installId);
        }
    }

    /** Test-accessible helper to push a snapshot directly to a player instance without Bukkit.getServer(). */
    void pushSnapshotToResolvedPlayer(Player player, InstallationRecord rec, String installId) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID pid = player.getUniqueId();
        if (!installId.equals(openInstallByPlayer.get(pid))) {
            return;
        }
        if (rec == null || !shouldPushViewerSnapshot(true, lifeGameManager.validateTableAccess(player, rec))) {
            sendCloseSnapshot(player, installId);
            return;
        }
        int boardRevision = lifeGameManager.boardRevisionFor(installId);
        Integer prevRev = lastSentBoardRevisionByPlayer.get(pid);
        boolean includeNodes = prevRev == null || prevRev.intValue() != boardRevision;
        WireSnapshot snap = lifeGameManager.buildSnapshotForViewer(
                rec, pid, "", "", includeNodes, System.currentTimeMillis());
        lastSentBoardRevisionByPlayer.put(pid, snap.boardRevision());
        sendSnapshot(player, snap);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChannelRegister(PlayerRegisterChannelEvent event) {
        if (event == null) {
            return;
        }
        String ch = event.getChannel();
        if (LifeGameWireCodec.S2C_CHANNEL.equals(ch) || LifeGameWireCodec.C2S_CHANNEL.equals(ch)) {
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
            lastSentBoardRevisionByPlayer.remove(pid);
            lastActionAtMs.remove(pid);
            closeUiGeneration(pid);
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!LifeGameWireCodec.C2S_CHANNEL.equals(channel) || player == null || !player.isOnline()) {
            return;
        }
        final WireAction action;
        try {
            action = LifeGameWireCodec.decodeActionC2S(message);
        } catch (IllegalArgumentException ex) {
            if (plugin != null) {
                plugin.getLogger().log(Level.FINE, "bad lounge_life_c2s from " + player.getName(), ex);
            }
            return;
        }
        if (!action.isValid()) {
            return;
        }
        UUID pid = player.getUniqueId();
        companionPlayers.add(pid);

        long now = System.currentTimeMillis();
        Long prev = lastActionAtMs.get(pid);
        if (prev != null && (now - prev) < ACTION_COOLDOWN_MS
                && action.actionId() != LifeGameWireCodec.ACT_CLOSE_UI) {
            return;
        }
        lastActionAtMs.put(pid, now);

        if (Bukkit.getServer() == null || Bukkit.isPrimaryThread()) {
            dispatchAction(player, action);
        } else if (plugin != null && plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, () -> dispatchAction(player, action));
        }
    }

    void dispatchAction(Player player, WireAction action) {
        if (!player.isOnline()) {
            return;
        }
        UUID pid = player.getUniqueId();
        if (action.actionId() == LifeGameWireCodec.ACT_CLOSE_UI) {
            handleCloseAction(pid, action.installId(), action.screenGeneration());
            return;
        }

        InstallationRecord rec = installationManager != null
                ? installationManager.get(action.installId()).orElse(null)
                : lifeGameManager.runtimeForInstall(action.installId()).map(TableRuntime::record).orElse(null);
        if (!lifeGameManager.acceptsTableRecord(rec)) {
            sendCloseSnapshot(player, action.installId());
            return;
        }

        boolean allowAwayExit = action.actionId() == LifeGameWireCodec.ACT_LEAVE_SEAT
                || action.actionId() == LifeGameWireCodec.ACT_FORFEIT_MATCH;
        if (!allowAwayExit && !lifeGameManager.validateTableAccess(player, rec)) {
            LoungeTexts.sendWarn(player, "テーブルから離れすぎています (8m 以内・同じワールドで操作してください)。");
            sendCloseSnapshot(player, rec.id());
            return;
        }

        openInstallByPlayer.put(pid, rec.id());
        openBaseGenerationByPlayer.computeIfAbsent(
                pid, ignored -> (long) lifeGameManager.currentBannerSeq(pid));

        ActionResult res = lifeGameManager.dispatchWireAction(player, rec, action);
        if (res != null && !res.ok()) {
            int boardRevision = lifeGameManager.boardRevisionFor(rec.id());
            Integer prevRev = lastSentBoardRevisionByPlayer.get(pid);
            boolean includeNodes = prevRev == null || prevRev.intValue() != boardRevision;
            WireSnapshot errSnap = lifeGameManager.buildSnapshotForViewer(
                    rec, pid, res.messageJp(), res.eventKind(), includeNodes, System.currentTimeMillis());
            lastSentBoardRevisionByPlayer.put(pid, errSnap.boardRevision());
            sendSnapshot(player, errSnap);
        }
    }

    private void sendSnapshot(Player player, WireSnapshot snapshot) {
        if (player == null || !player.isOnline()) {
            return;
        }
        try {
            byte[] payload = LifeGameWireCodec.encodeSnapshotS2C(snapshot);
            player.sendPluginMessage(plugin, LifeGameWireCodec.S2C_CHANNEL, payload);
        } catch (RuntimeException ex) {
            if (plugin != null) {
                plugin.getLogger().log(Level.FINE, "lounge_life_s2c send skipped for " + player.getName(), ex);
            }
        }
    }
}
