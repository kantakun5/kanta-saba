package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatTreeProtocolCodec;
import dev.fugu.combat.core.CombatTreeProtocolCodec.TreeNodeDto;
import dev.fugu.combat.core.CombatTreeProtocolCodec.TreeSnapshot;
import dev.fugu.combat.core.RuneEffectAggregator;
import dev.fugu.combat.core.RuneTreeRegistry;
import dev.fugu.combat.core.RuneTreeRegistry.NodeTier;
import dev.fugu.combat.core.RuneTreeRegistry.Pool;
import dev.fugu.combat.core.RuneTreeRegistry.RuneNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Companion plugin-channel bridge for the 3-tree 458-node PoE radial rune system
 * (S2C {@code fugu:combat_tree_s2c} FCT1, C2S {@code fugu:combat_tree_c2s} FCR1).
 */
public final class RuneTreeBridge implements Listener, PluginMessageListener {
    private final JavaPlugin plugin;
    private final PlayerCombatStore store;
    private final CombatTreeService treeService;
    private final CombatModeService modeService;
    private final CombatCompanionBridge companionBridge;
    private final CombatTreeProtocolCodec.C2sRateLimiter rateLimiter =
            new CombatTreeProtocolCodec.C2sRateLimiter();
    private final Map<UUID, String> lastView = new ConcurrentHashMap<>();

    public RuneTreeBridge(
            JavaPlugin plugin,
            PlayerCombatStore store,
            CombatTreeService treeService,
            CombatModeService modeService,
            CombatCompanionBridge companionBridge) {
        this.plugin = plugin;
        this.store = store;
        this.treeService = treeService;
        this.modeService = modeService;
        this.companionBridge = companionBridge;
    }

    public void start() {
        plugin.getServer()
                .getMessenger()
                .registerOutgoingPluginChannel(plugin, CombatTreeProtocolCodec.CHANNEL_TREE_S2C);
        plugin.getServer()
                .getMessenger()
                .registerIncomingPluginChannel(plugin, CombatTreeProtocolCodec.CHANNEL_TREE_C2S, this);
    }

    public void stop() {
        plugin.getServer()
                .getMessenger()
                .unregisterOutgoingPluginChannel(plugin, CombatTreeProtocolCodec.CHANNEL_TREE_S2C);
        plugin.getServer()
                .getMessenger()
                .unregisterIncomingPluginChannel(plugin, CombatTreeProtocolCodec.CHANNEL_TREE_C2S, this);
        lastView.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        for (long delay : new long[] {20L, 60L}) {
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (player.isOnline()) {
                                    pushSummarySilent(player);
                                }
                            },
                            delay);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        rateLimiter.remove(id);
        lastView.remove(id);
    }

    public boolean openTree(Player player, String view) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        if (!player.getListeningPluginChannels().contains(CombatTreeProtocolCodec.CHANNEL_TREE_S2C)) {
            return false;
        }
        String resolved = resolveView(player, view);
        lastView.put(player.getUniqueId(), resolved);
        return sendSnapshot(player, true, resolved, "");
    }

    public void pushSummarySilent(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (!player.getListeningPluginChannels().contains(CombatTreeProtocolCodec.CHANNEL_TREE_S2C)) {
            return;
        }
        String view = lastView.getOrDefault(player.getUniqueId(), RuneTreeRegistry.COMBAT_TREE_ID);
        sendSnapshot(player, false, view, "");
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!CombatTreeProtocolCodec.CHANNEL_TREE_C2S.equals(channel) || player == null) {
            return;
        }
        if (!player.hasPermission("fugu.combat.use")) {
            return;
        }
        if (!rateLimiter.allow(player.getUniqueId(), System.currentTimeMillis())) {
            return;
        }
        String action;
        try {
            action = CombatTreeProtocolCodec.decodeActionC2S(message);
        } catch (IllegalArgumentException ex) {
            plugin.getLogger()
                    .warning("Invalid combat_tree_c2s from " + player.getName() + ": " + ex.getMessage());
            return;
        }
        handleAction(player, action);
    }

    private void handleAction(Player player, String action) {
        UUID id = player.getUniqueId();
        if ("CLOSE".equals(action)) {
            return;
        }
        if ("OPEN".equals(action)) {
            String view = lastView.getOrDefault(id, RuneTreeRegistry.COMBAT_TREE_ID);
            sendSnapshot(player, true, view, "");
            return;
        }
        if ("REFRESH".equals(action)) {
            String view = lastView.getOrDefault(id, RuneTreeRegistry.COMBAT_TREE_ID);
            sendSnapshot(player, false, view, "");
            return;
        }
        if (action.startsWith("OPEN:") || action.startsWith("VIEW:")) {
            boolean open = action.startsWith("OPEN:");
            String rawView = action.substring(5);
            String resolved = resolveView(player, rawView);
            lastView.put(id, resolved);
            sendSnapshot(player, open, resolved, "");
            return;
        }
        if (action.startsWith("UNLOCK:")) {
            String nodeId = action.substring(7);
            CombatTreeService.ActionResult result = treeService.unlockRune(player, nodeId);
            String fallbackView = RuneTreeRegistry.byId(nodeId).map(RuneNode::treeId).orElse(RuneTreeRegistry.COMBAT_TREE_ID);
            String view = lastView.getOrDefault(id, fallbackView);
            sendSnapshot(player, false, view, result.message());
            if (companionBridge != null) {
                companionBridge.pushImmediate(player, result.ok() ? result.message() : "");
            }
            return;
        }
        if (action.startsWith("TOGGLE:")) {
            String nodeId = action.substring(7);
            boolean inCombat = modeService != null && modeService.inCombat(player);
            CombatTreeService.ActionResult result = treeService.toggleRuneEquip(player, nodeId, inCombat);
            String fallbackView = RuneTreeRegistry.byId(nodeId).map(RuneNode::treeId).orElse(RuneTreeRegistry.COMBAT_TREE_ID);
            String view = lastView.getOrDefault(id, fallbackView);
            sendSnapshot(player, false, view, result.message());
            if (companionBridge != null) {
                companionBridge.pushImmediate(player, result.ok() ? result.message() : "");
            }
            return;
        }
        if (action.startsWith("RESPEC:")) {
            boolean inCombat = modeService != null && modeService.inCombat(player);
            CombatPlayer data = store.getOrCreate(player);
            CombatTreeService.ActionResult result;
            if ("RESPEC:combat".equals(action)) {
                result = treeService.respecRunePool(player, Pool.COMBAT, null, inCombat);
            } else if ("RESPEC:life".equals(action)) {
                result = treeService.respecRunePool(player, Pool.LIFE, null, inCombat);
            } else if ("RESPEC:job".equals(action)) {
                CombatJob targetJob = data.job() != null ? data.job() : CombatJob.HUNTER;
                result = treeService.respecRunePool(player, Pool.JOB, targetJob, inCombat);
            } else if (action.startsWith("RESPEC:job:")) {
                CombatJob targetJob = CombatJob.fromId(action.substring(11)).orElse(null);
                result = treeService.respecRunePool(player, Pool.JOB, targetJob, inCombat);
            } else {
                result = CombatTreeService.ActionResult.fail("不明なリスペック対象");
            }
            String view = lastView.getOrDefault(id, RuneTreeRegistry.COMBAT_TREE_ID);
            sendSnapshot(player, false, view, result.message());
            if (companionBridge != null) {
                companionBridge.pushImmediate(player, result.ok() ? result.message() : "");
            }
        }
    }

    private boolean sendSnapshot(Player player, boolean open, String view, String notice) {
        if (!player.getListeningPluginChannels().contains(CombatTreeProtocolCodec.CHANNEL_TREE_S2C)) {
            return false;
        }
        try {
            TreeSnapshot snapshot = buildSnapshot(player, open, view, notice);
            byte[] packet = CombatTreeProtocolCodec.encodeSnapshotS2C(snapshot);
            player.sendPluginMessage(plugin, CombatTreeProtocolCodec.CHANNEL_TREE_S2C, packet);
            return true;
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("combat_tree_s2c send failed: " + ex.getMessage());
            return false;
        }
    }

    private TreeSnapshot buildSnapshot(Player player, boolean open, String view, String notice) {
        UUID id = player.getUniqueId();
        treeService.syncAndMigrate(id);
        CombatPlayer data = store.getOrCreate(player);
        CombatJob activeJob = data.job();
        CombatJob effectiveJob = activeJob != null ? activeJob : CombatJob.HUNTER;
        CombatJob viewedJob = CombatJob.fromId(view).orElse(effectiveJob);

        int combatAvail = treeService.combatPoolAvailableSp(id);
        int combatTotal = treeService.combatPoolTotalSp(id);
        int lifeAvail = treeService.lifePoolAvailableSp(id);
        int lifeTotal = treeService.lifePoolTotalSp(id);
        int jobAvail = treeService.jobPoolAvailableSp(id, viewedJob);
        int jobTotal = treeService.jobPoolTotalSp(id, viewedJob);
        long jobXp = data.jobXp(viewedJob);
        boolean inCombat = modeService != null && modeService.inCombat(player);

        Set<String> activeEquippedJobRunes =
                activeJob == null ? Set.of() : data.equippedJobRunes(activeJob);
        List<String> summaryLines =
                RuneEffectAggregator.buildActiveSummaryLines(
                        activeJob, data.equippedGlobalRunes(), activeEquippedJobRunes);

        List<RuneNode> treeNodes = RuneTreeRegistry.nodesForTree(view);
        List<TreeNodeDto> dtos = new ArrayList<>(treeNodes.size());
        for (RuneNode node : treeNodes) {
            boolean isJob = node.job() != null;
            CombatJob nodeJob = node.job();
            Set<String> unlockedSet =
                    isJob ? data.jobRunes(nodeJob) : data.globalRunes();
            Set<String> equippedSet =
                    isJob ? data.equippedJobRunes(nodeJob) : data.equippedGlobalRunes();
            boolean unlocked = unlockedSet.contains(node.id()) || node.tier() == NodeTier.CORE;
            boolean equipped = equippedSet.contains(node.id()) || node.tier() == NodeTier.CORE;

            int availSpForNode;
            if (node.pool() == Pool.COMBAT) {
                availSpForNode = combatAvail;
            } else if (node.pool() == Pool.LIFE) {
                availSpForNode = lifeAvail;
            } else if (node.pool() == Pool.JOB) {
                availSpForNode = treeService.jobPoolAvailableSp(id, nodeJob);
            } else {
                availSpForNode = 0;
            }

            boolean unlockable = false;
            String reason = "";
            if (node.tier() == NodeTier.CORE) {
                reason = "コア";
            } else if (unlocked) {
                reason = equipped ? "装備中 (クリックで外す)" : "解放済み (クリックで装備)";
            } else {
                RuneTreeRegistry.UnlockCheck check =
                        RuneTreeRegistry.canUnlock(unlockedSet, node.id(), availSpForNode);
                unlockable = check.ok();
                reason = check.ok() ? "クリックで習得 (" + node.costSp() + " SP)" : check.message();
            }

            dtos.add(
                    new TreeNodeDto(
                            node.id(),
                            node.treeId(),
                            node.pool().name(),
                            node.branch(),
                            node.branchColor(),
                            node.tier().name(),
                            node.name(),
                            node.benefit(),
                            node.drawback(),
                            node.synergy(),
                            node.costSp(),
                            node.x(),
                            node.y(),
                            node.requiresAny(),
                            node.exclusiveGroup(),
                            unlocked,
                            equipped,
                            unlockable,
                            reason));
        }

        return new TreeSnapshot(
                CombatTreeProtocolCodec.VERSION,
                open,
                view,
                activeJob == null ? "" : activeJob.id(),
                activeJob == null ? "未選択" : activeJob.display(),
                inCombat,
                combatAvail,
                combatTotal,
                data.combatXp(),
                lifeAvail,
                lifeTotal,
                data.lifeXp(),
                jobAvail,
                jobTotal,
                jobXp,
                notice == null ? "" : notice,
                summaryLines,
                dtos);
    }

    private String resolveView(Player player, String rawView) {
        if (rawView == null || rawView.isBlank()) {
            return RuneTreeRegistry.COMBAT_TREE_ID;
        }
        String norm = rawView.trim().toLowerCase(Locale.ROOT);
        if ("global".equals(norm)) {
            return RuneTreeRegistry.COMBAT_TREE_ID;
        }
        if ("job".equals(norm)) {
            CombatJob job = store.getOrCreate(player).job();
            return job == null ? CombatJob.HUNTER.id() : job.id();
        }
        if (RuneTreeRegistry.COMBAT_TREE_ID.equals(norm)
                || RuneTreeRegistry.LIFE_TREE_ID.equals(norm)
                || CombatJob.fromId(norm).isPresent()) {
            return norm;
        }
        return RuneTreeRegistry.COMBAT_TREE_ID;
    }
}
