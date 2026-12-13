package dev.fugu.paper.companion;

import dev.fugu.companion.bridge.CoordinateShareService;
import dev.fugu.companion.protocol.ActionC2S;
import dev.fugu.companion.protocol.CompanionChannel;
import java.io.File;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/** Server-authoritative coordinate share + TAB visibility (I-020 / D-044). */
public final class CoordinateShareBridge implements Listener, PluginMessageListener {
    private final JavaPlugin plugin;
    private final CoordinateShareService service;
    private final long shareCooldownMs;
    private final Map<UUID, Long> lastShareMs = new ConcurrentHashMap<>();
    private final File prefsFile;
    private final String actionChannel;
    private final CoordinateShareService.VisibilityChangeListener visibilityPersistenceListener =
            (playerId, before, after) -> {
                try {
                    savePlayerPreference(UUID.fromString(playerId), after);
                } catch (IllegalArgumentException ignored) {
                    // Non-UUID player ids have no persisted preference slot.
                }
            };

    public CoordinateShareBridge(JavaPlugin plugin) {
        this.plugin = plugin;
        this.shareCooldownMs = Math.max(0L, plugin.getConfig().getLong("coords-share-cooldown-ms", 3000L));
        this.prefsFile = new File(plugin.getDataFolder(), "coords-preferences.yml");
        this.actionChannel = CompanionChannel.ACTION_C2S.namespacedId();
        this.service =
                new CoordinateShareService(
                        playerId -> {
                            UUID uuid;
                            try {
                                uuid = UUID.fromString(playerId);
                            } catch (IllegalArgumentException ex) {
                                return Optional.empty();
                            }
                            Player player = Bukkit.getPlayer(uuid);
                            if (player == null || !player.isOnline()) {
                                return Optional.empty();
                            }
                            if (player.isInvisible()
                                    || player.hasPotionEffect(PotionEffectType.INVISIBILITY)
                                    || player.getGameMode() == GameMode.SPECTATOR) {
                                return Optional.empty();
                            }
                            World world = player.getWorld();
                            return Optional.of(
                                    new CoordinateShareService.ServerCoordinates(
                                            worldDisplayName(world),
                                            player.getLocation().getX(),
                                            player.getLocation().getY(),
                                            player.getLocation().getZ(),
                                            world.getName()));
                        });
        loadPreferences();
        // Registered after loadPreferences so replaying persisted values does not rewrite the file.
        service.addVisibilityChangeListener(visibilityPersistenceListener);
    }

    public CoordinateShareService service() {
        return service;
    }

    public void start() {
        Bukkit.getServicesManager()
                .register(CoordinateShareService.class, service, plugin, ServicePriority.Normal);
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, actionChannel, this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void stop() {
        service.removeVisibilityChangeListener(visibilityPersistenceListener);
        savePreferences();
        Bukkit.getServicesManager().unregister(CoordinateShareService.class, service);
        HandlerList.unregisterAll(this);
        plugin.getServer().getMessenger().unregisterIncomingPluginChannel(plugin, actionChannel, this);
        lastShareMs.clear();
    }

    public boolean shareFromCommand(Player player) {
        return share(player, ActionC2S.shareCoordinates(System.nanoTime(), player.getEntityId()));
    }

    public boolean share(Player player, ActionC2S action) {
        if (!player.hasPermission("fugu.coords.share")) {
            player.sendMessage(Component.text("権限がありません (fugu.coords.share)", NamedTextColor.RED));
            return false;
        }
        long now = System.currentTimeMillis();
        Long last = lastShareMs.get(player.getUniqueId());
        if (last != null && now - last < shareCooldownMs) {
            long waitSec = (shareCooldownMs - (now - last) + 999L) / 1000L;
            player.sendMessage(
                    Component.text("座標共有はあと " + waitSec + " 秒お待ちください", NamedTextColor.RED));
            return false;
        }
        CoordinateShareService.ShareResult result =
                service.handleAction(player.getUniqueId().toString(), action);
        if (result.coordinates().isEmpty() || !result.shared()) {
            player.sendMessage(Component.text("現在地を取得できません", NamedTextColor.RED));
            return false;
        }
        lastShareMs.put(player.getUniqueId(), now);
        service.notifyCoordinateShared(
                player.getUniqueId().toString(),
                player.getWorld().getName(),
                result.coordinates().get().worldName(),
                result.coordinates().get().x(),
                result.coordinates().get().y(),
                result.coordinates().get().z(),
                now);
        Bukkit.broadcast(CoordinateMessages.shareBroadcast(player, result.coordinates().get()));
        return true;
    }

    public boolean setVisibility(Player player, CoordinateShareService.Visibility visibility) {
        if (!player.hasPermission("fugu.coords.visibility")) {
            player.sendMessage(
                    Component.text("権限がありません (fugu.coords.visibility)", NamedTextColor.RED));
            return false;
        }
        // The visibility-change listener persists the preference; saving again here would double-write.
        service.setVisibility(player.getUniqueId().toString(), visibility);
        player.sendMessage(
                Component.text(
                        "TAB座標表示: " + visibility.name().toLowerCase(Locale.ROOT),
                        NamedTextColor.GREEN));
        return true;
    }

    public record PanelShareResult(boolean shared, String message) {}

    public CoordinateShareService.Visibility visibilityOf(UUID playerId) {
        return service.visibilityOf(playerId.toString());
    }

    public CoordinateShareService.ServerCoordinates currentCoordinates(Player player) {
        return new CoordinateShareService.ServerCoordinates(
                worldDisplayName(player.getWorld()),
                player.getLocation().getX(),
                player.getLocation().getY(),
                player.getLocation().getZ(),
                player.getWorld().getName());
    }

    public PanelShareResult shareFromPanel(Player player) {
        if (!player.hasPermission("fugu.coords.share")) {
            return new PanelShareResult(false, "権限がありません (fugu.coords.share)");
        }
        long now = System.currentTimeMillis();
        Long last = lastShareMs.get(player.getUniqueId());
        if (last != null && now - last < shareCooldownMs) {
            long waitSec = (shareCooldownMs - (now - last) + 999L) / 1000L;
            return new PanelShareResult(false, "座標共有はあと " + waitSec + " 秒お待ちください");
        }
        CoordinateShareService.ShareResult result =
                service.handleAction(
                        player.getUniqueId().toString(),
                        ActionC2S.shareCoordinates(System.nanoTime(), player.getEntityId()));
        if (result.coordinates().isEmpty() || !result.shared()) {
            return new PanelShareResult(false, "現在地を取得できません");
        }
        lastShareMs.put(player.getUniqueId(), now);
        service.notifyCoordinateShared(
                player.getUniqueId().toString(),
                player.getWorld().getName(),
                result.coordinates().get().worldName(),
                result.coordinates().get().x(),
                result.coordinates().get().y(),
                result.coordinates().get().z(),
                now);
        Bukkit.broadcast(CoordinateMessages.shareBroadcast(player, result.coordinates().get()));
        return new PanelShareResult(
                true,
                "現在座標をチャットに共有しました ("
                        + CoordinateShareService.formatChatLine(result.coordinates().get())
                        + ")");
    }

    public Optional<CoordinateShareService.ServerCoordinates> tabCoordinates(Player player) {
        return service.tabCoordinates(player.getUniqueId().toString());
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!actionChannel.equals(channel)) {
            return;
        }
        try {
            ActionC2S action = ActionC2S.decode(message);
            Bukkit.getScheduler().runTask(plugin, () -> share(player, action));
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "coords action decode failed for " + player.getName(), ex);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        applyStoredVisibility(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        savePlayerPreference(
                event.getPlayer().getUniqueId(),
                service.visibilityOf(event.getPlayer().getUniqueId().toString()));
    }

    private void applyStoredVisibility(UUID uuid) {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(prefsFile);
        String raw = yaml.getString("players." + uuid);
        if (raw == null) {
            return;
        }
        CoordinateShareService.parseVisibility(raw)
                .ifPresent(v -> service.setVisibility(uuid.toString(), v));
    }

    private void loadPreferences() {
        if (!prefsFile.exists()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(prefsFile);
        ConfigurationSection section = yaml.getConfigurationSection("players");
        if (section == null) {
            return;
        }
        for (String uuidStr : section.getKeys(false)) {
            try {
                UUID uuid = UUID.fromString(uuidStr);
                CoordinateShareService.parseVisibility(section.getString(uuidStr))
                        .ifPresent(v -> service.setVisibility(uuid.toString(), v));
            } catch (IllegalArgumentException ignored) {
                // skip corrupt keys
            }
        }
    }

    private void savePlayerPreference(UUID uuid, CoordinateShareService.Visibility visibility) {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(prefsFile);
        yaml.set("players." + uuid, visibility.name().toLowerCase(Locale.ROOT));
        try {
            if (!plugin.getDataFolder().exists()) {
                plugin.getDataFolder().mkdirs();
            }
            yaml.save(prefsFile);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to save coords preferences", ex);
        }
    }

    private void savePreferences() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            savePlayerPreference(
                    player.getUniqueId(), service.visibilityOf(player.getUniqueId().toString()));
        }
    }

    static String worldDisplayName(World world) {
        return switch (world.getEnvironment()) {
            case NORMAL -> "Overworld";
            case NETHER -> "Nether";
            case THE_END -> "The End";
            default -> world.getName();
        };
    }
}
