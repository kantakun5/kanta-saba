package dev.fugu.companion.bridge;

import dev.fugu.companion.protocol.CompanionChannel;
import dev.fugu.companion.protocol.FovS2C;
import dev.fugu.companion.protocol.HelloC2S;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

final class CompanionFovBukkitService implements CompanionFovService, Listener, PluginMessageListener {
    private final JavaPlugin plugin;
    private final String fovChannel = CompanionChannel.FOV_S2C.namespacedId();
    private final String helloChannel = CompanionChannel.HELLO_C2S.namespacedId();
    private final Map<UUID, FovAudience.Support> support = new ConcurrentHashMap<>();

    CompanionFovBukkitService(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, fovChannel);
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, helloChannel, this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    void stop() {
        HandlerList.unregisterAll(this);
        plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, fovChannel);
        plugin.getServer().getMessenger().unregisterIncomingPluginChannel(plugin, helloChannel, this);
        support.clear();
    }

    boolean ownedBy(JavaPlugin owner) {
        return this.plugin == owner;
    }

    @Override
    public boolean sendFov(Player player, double multiplier, int fadeInTicks, int holdTicks, int fadeOutTicks) {
        if (!ready(player)) {
            return false;
        }
        return deliver(player, new FovS2C(multiplier, fadeInTicks, holdTicks, fadeOutTicks).encode());
    }

    @Override
    public void resetFov(Player player) {
        sendFov(player, 1.0d, 0, 0, FovS2C.DEFAULT_FADE_TICKS);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (player == null || !helloChannel.equals(channel)) {
            return;
        }
        try {
            HelloC2S hello = HelloC2S.decode(message);
            support.put(
                    player.getUniqueId(),
                    FovAudience.clientAccepts(hello) ? FovAudience.Support.READY : FovAudience.Support.OLD);
        } catch (RuntimeException ex) {
            support.put(player.getUniqueId(), FovAudience.Support.OLD);
            plugin.getLogger().log(Level.FINE, "fov hello ignored", ex);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        support.remove(event.getPlayer().getUniqueId());
    }

    private boolean ready(Player player) {
        if (player == null) {
            return false;
        }
        FovAudience.Support known = support.get(player.getUniqueId());
        FovAudience.Support judged =
                known != null ? known : FovAudience.support(null, listeningFov(player));
        if (known == null && judged == FovAudience.Support.READY) {
            support.put(player.getUniqueId(), judged);
        }
        return FovAudience.shouldSend(judged);
    }

    private boolean listeningFov(Player player) {
        try {
            for (String channel : player.getListeningPluginChannels()) {
                if (fovChannel.equalsIgnoreCase(channel)) {
                    return true;
                }
            }
        } catch (RuntimeException ex) {
            return false;
        }
        return false;
    }

    private boolean deliver(Player player, byte[] payload) {
        try {
            player.sendPluginMessage(plugin, fovChannel, payload);
            return true;
        } catch (RuntimeException first) {
            addListening(player);
            try {
                player.sendPluginMessage(plugin, fovChannel, payload);
                return true;
            } catch (RuntimeException retry) {
                plugin.getLogger().log(Level.FINE, "fov plugin message skipped", retry);
                return false;
            }
        }
    }

    private void addListening(Player player) {
        try {
            player.getClass().getMethod("addChannel", String.class).invoke(player, fovChannel);
        } catch (ReflectiveOperationException ex) {
            plugin.getLogger().log(Level.FINE, "fov addChannel missing", ex);
        }
    }
}
