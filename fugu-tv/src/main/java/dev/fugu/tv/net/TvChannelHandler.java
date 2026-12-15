package dev.fugu.tv.net;

import dev.fugu.tv.core.protocol.TvProtocolConstants;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.jetbrains.annotations.NotNull;

/**
 * Seven-channel plugin-message registration boundary (design section 5.2):
 * five S2C outgoing channels plus two C2S incoming channels. Channel or
 * direction mismatches are dropped by {@link TvSubscriptionManager} with
 * zero sends and zero ledger writes; this handler additionally refuses every
 * message while unregistered.
 */
public final class TvChannelHandler implements PluginMessageListener {

    public static final List<String> S2C_CHANNELS = List.of(
            TvProtocolConstants.STATE_CHANNEL,
            TvProtocolConstants.QUEUE_CHANNEL,
            TvProtocolConstants.HOME_CHANNEL,
            TvProtocolConstants.CLOCK_S2C_CHANNEL,
            TvProtocolConstants.ACTION_S2C_CHANNEL);

    public static final List<String> C2S_CHANNELS = List.of(
            TvProtocolConstants.CLOCK_C2S_CHANNEL,
            TvProtocolConstants.ACTION_CHANNEL);

    /** All seven channels in registration order. */
    public static final List<String> ALL_CHANNELS = List.of(
            TvProtocolConstants.STATE_CHANNEL,
            TvProtocolConstants.QUEUE_CHANNEL,
            TvProtocolConstants.HOME_CHANNEL,
            TvProtocolConstants.CLOCK_S2C_CHANNEL,
            TvProtocolConstants.ACTION_S2C_CHANNEL,
            TvProtocolConstants.CLOCK_C2S_CHANNEL,
            TvProtocolConstants.ACTION_CHANNEL);

    private final Plugin plugin;
    private final TvSubscriptionManager manager;
    private volatile boolean registered;

    public TvChannelHandler(Plugin plugin, TvSubscriptionManager manager) {
        this.plugin = plugin;
        this.manager = manager;
    }

    /** Test/offline constructor: registration toggles an in-memory flag only. */
    public TvChannelHandler(TvSubscriptionManager manager) {
        this(null, manager);
    }

    /**
     * Registers outgoing S2C and incoming C2S channels with Bukkit.
     *
     * @return false when no live plugin is bound (offline/test mode)
     */
    public boolean registerChannels() {
        if (plugin != null) {
            var messenger = plugin.getServer().getMessenger();
            for (String channel : S2C_CHANNELS) {
                messenger.registerOutgoingPluginChannel(plugin, channel);
            }
            for (String channel : C2S_CHANNELS) {
                messenger.registerIncomingPluginChannel(plugin, channel, this);
            }
        }
        registered = true;
        return plugin != null;
    }

    public void unregisterChannels() {
        if (plugin != null) {
            var messenger = plugin.getServer().getMessenger();
            for (String channel : C2S_CHANNELS) {
                messenger.unregisterIncomingPluginChannel(plugin, channel);
            }
            for (String channel : S2C_CHANNELS) {
                messenger.unregisterOutgoingPluginChannel(plugin, channel);
            }
        }
        registered = false;
    }

    public boolean isRegistered() {
        return registered;
    }

    @Override
    public void onPluginMessageReceived(@NotNull String channel, @NotNull Player player, @NotNull byte[] message) {
        if (!registered || manager == null) {
            return;
        }
        manager.handleMessage(new BukkitPlayerView(player), channel, message);
    }

    /** Bukkit-free entry point used by tests and by {@link #onPluginMessageReceived}. */
    public void handleMessage(TvSubscriptionManager.PlayerView view, String channel, byte[] raw) {
        if (!registered || manager == null || view == null) {
            return;
        }
        manager.handleMessage(view, channel, raw);
    }

    /** Production sender: resolves the live player at send time; offline players receive nothing. */
    public static TvSubscriptionManager.OutgoingSender outgoingSender(Plugin plugin) {
        return (player, channel, payload) -> {
            if (player == null || channel == null || payload == null) {
                return;
            }
            Player online = Bukkit.getPlayer(player);
            if (online == null || !online.isOnline()) {
                return;
            }
            if (plugin != null) {
                online.sendPluginMessage(plugin, channel, payload);
            }
        };
    }

    /** Live Bukkit-backed {@link TvSubscriptionManager.PlayerView}. */
    public static final class BukkitPlayerView implements TvSubscriptionManager.PlayerView {
        private final Player player;

        public BukkitPlayerView(Player player) {
            this.player = player;
        }

        public Player player() {
            return player;
        }

        @Override public UUID uuid() { return player.getUniqueId(); }
        @Override public String name() { return player.getName(); }
        @Override public boolean online() { return player.isOnline(); }
        @Override public boolean dead() { return player.isDead(); }
        @Override public boolean hasPermission(String node) { return player.hasPermission(node); }
        @Override public Set<String> listeningChannels() { return player.getListeningPluginChannels(); }
        @Override public String worldName() {
            return player.getWorld() == null ? null : player.getWorld().getName();
        }
        @Override public double x() { return player.getLocation().getX(); }
        @Override public double y() { return player.getLocation().getY(); }
        @Override public double z() { return player.getLocation().getZ(); }
    }
}
