package dev.fugu.enchant.forge;

import dev.fugu.enchant.forge.ForgeWireCodec.DecodedAction;
import dev.fugu.enchant.forge.ForgeWireCodec.SnapshotPayload;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Bidirectional plugin-channel bridge for Enchant Forge Companion UI ({@code fugu:forge_s2c} /
 * {@code fugu:forge_c2s}) and 32m 3D hammering broadcast ({@code fugu:forge_motion_s2c}).
 */
public final class ForgeCompanionBridge implements PluginMessageListener, Listener {
    private static final long ACTION_RATE_LIMIT_MS = 120L;

    private final JavaPlugin plugin;
    private final ForgeSessionService service;
    private final Map<UUID, Long> lastActionAtMs = new ConcurrentHashMap<>();
    private boolean registered;

    public ForgeCompanionBridge(JavaPlugin plugin, ForgeSessionService service) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.service = Objects.requireNonNull(service, "service");
    }

    public void register() {
        if (registered) {
            return;
        }
        var messenger = plugin.getServer().getMessenger();
        messenger.registerOutgoingPluginChannel(plugin, ForgeWireCodec.CHANNEL_S2C);
        messenger.registerOutgoingPluginChannel(plugin, ForgeWireCodec.CHANNEL_MOTION_S2C);
        messenger.registerIncomingPluginChannel(plugin, ForgeWireCodec.CHANNEL_C2S, this);
        registered = true;
    }

    public void unregister() {
        if (!registered) {
            return;
        }
        var messenger = plugin.getServer().getMessenger();
        messenger.unregisterOutgoingPluginChannel(plugin, ForgeWireCodec.CHANNEL_S2C);
        messenger.unregisterOutgoingPluginChannel(plugin, ForgeWireCodec.CHANNEL_MOTION_S2C);
        messenger.unregisterIncomingPluginChannel(plugin, ForgeWireCodec.CHANNEL_C2S, this);
        lastActionAtMs.clear();
        registered = false;
    }

    public boolean supportsCompanion(Player player) {
        return player != null && player.getListeningPluginChannels().contains(ForgeWireCodec.CHANNEL_S2C);
    }

    public void pushSnapshot(Player player, SnapshotPayload snap) {
        if (!plugin.isEnabled() || player == null || !player.isOnline() || snap == null) {
            return;
        }
        if (!supportsCompanion(player)) {
            return;
        }
        try {
            byte[] bytes = ForgeWireCodec.encodeSnapshot(snap);
            player.sendPluginMessage(plugin, ForgeWireCodec.CHANNEL_S2C, bytes);
        } catch (RuntimeException ignored) {
            // plugin disabling or disconnecting
        }
    }

    public void broadcastMotion(World world, Location center, byte[] payload) {
        if (!plugin.isEnabled() || world == null || center == null || payload == null) {
            return;
        }
        for (Player target : world.getPlayers()) {
            if (target == null || !target.isOnline()) {
                continue;
            }
            if (!target.getListeningPluginChannels().contains(ForgeWireCodec.CHANNEL_MOTION_S2C)) {
                continue;
            }
            if (ForgeWorldStage.isWithinBroadcastRadius(center, target.getLocation())) {
                try {
                    target.sendPluginMessage(plugin, ForgeWireCodec.CHANNEL_MOTION_S2C, payload);
                } catch (RuntimeException ignored) {
                    // best-effort broadcast
                }
            }
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!ForgeWireCodec.CHANNEL_C2S.equals(channel) || player == null || !player.isOnline()) {
            return;
        }
        long now = System.currentTimeMillis();
        Long prev = lastActionAtMs.get(player.getUniqueId());
        Optional<DecodedAction> decodedOpt = ForgeWireCodec.decodeAction(message);
        if (decodedOpt.isEmpty()) {
            return;
        }
        DecodedAction action = decodedOpt.get();
        // Allow CLOSE and OPEN_CLASSIC unconditionally without rate-limit drop
        boolean exempt =
                action.kind() == ForgeWireCodec.ActionKind.CLOSE
                        || action.kind() == ForgeWireCodec.ActionKind.OPEN_CLASSIC;
        if (!exempt && prev != null && (now - prev) < ACTION_RATE_LIMIT_MS) {
            return;
        }
        if (action.kind() != ForgeWireCodec.ActionKind.CLOSE) {
            lastActionAtMs.put(player.getUniqueId(), now);
        }

        switch (action.kind()) {
            case SELECT_BASE -> service.handleSelectBase(player, action.intParam());
            case SELECT_MATERIAL -> service.handleSelectMaterial(player, action.intParam());
            case CLEAR_BASE -> service.handleClearBase(player);
            case CLEAR_MATERIAL -> service.handleClearMaterial(player);
            case TOGGLE_ENCHANT -> service.handleToggleEnchant(player, action.strParam());
            case SELECT_ALL -> service.handleSelectAll(player);
            case CLEAR_SELECTION -> service.handleClearSelection(player);
            case START_FORGE -> service.handleStartForge(player, action.strParam());
            case RESET_PREP -> service.handleResetPrep(player);
            case OPEN_CLASSIC -> service.handleSwitchToClassic(player);
            case CLOSE -> service.handleClose(player);
            case OPEN_CURRENT_ANVIL -> service.tryOpenFromCurrentAnvilContainer(player, supportsCompanion(player));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lastActionAtMs.remove(event.getPlayer().getUniqueId());
    }
}
