package dev.fugu.mob.koma;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Server-side Companion Koma Battle bridge over {@code fugu:koma_s2c} ({@code FKM1} v1) and
 * {@code fugu:koma_c2s} ({@code FKA1} v1).
 */
public class KomaCompanionBridge implements PluginMessageListener, Listener {
    private static final long ACTION_COOLDOWN_MS = 40L;

    private final JavaPlugin plugin;
    private final Map<UUID, Long> lastActionAtMs = new ConcurrentHashMap<>();
    private volatile BiConsumer<Player, KomaWireCodec.Action> actionHandler = (p, a) -> {};

    public KomaCompanionBridge(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void setActionHandler(BiConsumer<Player, KomaWireCodec.Action> actionHandler) {
        this.actionHandler = actionHandler == null ? (p, a) -> {} : actionHandler;
    }

    public void register() {
        if (plugin == null || Bukkit.getServer() == null) {
            return;
        }
        Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, KomaWireCodec.S2C_CHANNEL);
        Bukkit.getMessenger()
                .registerIncomingPluginChannel(plugin, KomaWireCodec.C2S_CHANNEL, this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void unregister() {
        lastActionAtMs.clear();
        if (plugin == null || Bukkit.getServer() == null) {
            return;
        }
        try {
            Bukkit.getMessenger().unregisterOutgoingPluginChannel(plugin, KomaWireCodec.S2C_CHANNEL);
            Bukkit.getMessenger()
                    .unregisterIncomingPluginChannel(plugin, KomaWireCodec.C2S_CHANNEL, this);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "koma companion channel unregister skipped", ex);
        }
        HandlerList.unregisterAll(this);
    }

    public boolean hasCompanion(Player player) {
        return player != null
                && player.isOnline()
                && player.getListeningPluginChannels().contains(KomaWireCodec.S2C_CHANNEL);
    }

    Player resolvePlayer(UUID playerId) {
        if (playerId == null || Bukkit.getServer() == null) {
            return null;
        }
        return Bukkit.getPlayer(playerId);
    }

    public void sendSnapshot(Player player, byte[] payload) {
        if (player == null
                || !player.isOnline()
                || payload == null
                || payload.length > KomaWireCodec.MAX_PACKET_BYTES) {
            return;
        }
        if (plugin == null) {
            return;
        }
        try {
            player.sendPluginMessage(plugin, KomaWireCodec.S2C_CHANNEL, payload);
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.FINE, "koma_s2c send skipped for " + player.getName(), ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event != null) {
            lastActionAtMs.remove(event.getPlayer().getUniqueId());
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!KomaWireCodec.C2S_CHANNEL.equals(channel) || player == null || !player.isOnline()) {
            return;
        }
        final KomaWireCodec.Action action;
        try {
            action = KomaWireCodec.decodeActionC2S(message);
        } catch (IllegalArgumentException ex) {
            if (plugin != null) {
                plugin.getLogger().log(Level.FINE, "bad koma_c2s from " + player.getName(), ex);
            }
            return;
        }
        long now = System.currentTimeMillis();
        UUID pid = player.getUniqueId();
        Long prev = lastActionAtMs.get(pid);
        if (prev != null && (now - prev) < ACTION_COOLDOWN_MS) {
            return;
        }
        lastActionAtMs.put(pid, now);

        if (Bukkit.getServer() == null || Bukkit.isPrimaryThread()) {
            actionHandler.accept(player, action);
        } else if (plugin != null && plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, () -> actionHandler.accept(player, action));
        }
    }
}
