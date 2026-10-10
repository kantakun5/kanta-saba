package dev.fugu.playerux;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/** Recent death locations per player (chat + /deathcoords). Persisted across restart. */
public final class DeathLocationStore {
    public static final int MAX_RECENT = 5;

    public record Entry(String worldName, String displayName, double x, double y, double z, long diedAtMs) {}

    private final JavaPlugin plugin;
    private final File storeFile;
    private final ConcurrentHashMap<UUID, List<Entry>> byPlayer = new ConcurrentHashMap<>();

    public DeathLocationStore(JavaPlugin plugin) {
        this.plugin = plugin;
        this.storeFile = new File(plugin.getDataFolder(), "last-deaths.yml");
        load();
    }

    public void record(UUID playerId, String worldName, String displayName, double x, double y, double z) {
        Entry entry = new Entry(worldName, displayName, x, y, z, System.currentTimeMillis());
        byPlayer.compute(
                playerId,
                (id, existing) -> {
                    List<Entry> next = new ArrayList<>();
                    next.add(entry);
                    if (existing != null) {
                        for (Entry old : existing) {
                            if (next.size() >= MAX_RECENT) {
                                break;
                            }
                            next.add(old);
                        }
                    }
                    return next;
                });
        savePlayer(playerId, recent(playerId));
    }

    public Optional<Entry> last(UUID playerId) {
        List<Entry> list = byPlayer.get(playerId);
        if (list == null || list.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(list.get(0));
    }

    /** Newest first, up to {@link #MAX_RECENT}. */
    public List<Entry> recent(UUID playerId) {
        List<Entry> list = byPlayer.get(playerId);
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        return Collections.unmodifiableList(list);
    }

    private void load() {
        if (!storeFile.exists()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(storeFile);
        ConfigurationSection root = yaml.getConfigurationSection("deaths");
        if (root == null) {
            return;
        }
        for (String key : root.getKeys(false)) {
            try {
                UUID id = UUID.fromString(key);
                ConfigurationSection sec = root.getConfigurationSection(key);
                if (sec == null) {
                    continue;
                }
                List<Entry> entries = new ArrayList<>();
                if (sec.isList("history")) {
                    List<?> raw = sec.getList("history");
                    if (raw != null) {
                        for (Object o : raw) {
                            if (!(o instanceof Map<?, ?> map)) {
                                continue;
                            }
                            entries.add(fromMap(map));
                            if (entries.size() >= MAX_RECENT) {
                                break;
                            }
                        }
                    }
                } else {
                    // legacy single-entry format
                    String world = sec.getString("world", "world");
                    String display = sec.getString("display", world);
                    entries.add(
                            new Entry(
                                    world,
                                    display,
                                    sec.getDouble("x"),
                                    sec.getDouble("y"),
                                    sec.getDouble("z"),
                                    sec.getLong("at")));
                }
                if (!entries.isEmpty()) {
                    byPlayer.put(id, entries);
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "Skipping corrupt death record " + key, ex);
            }
        }
    }

    private Entry fromMap(Map<?, ?> map) {
        Object worldObj = map.get("world");
        String world = worldObj == null ? "world" : String.valueOf(worldObj);
        Object displayObj = map.get("display");
        String display = displayObj == null ? world : String.valueOf(displayObj);
        return new Entry(
                world,
                display,
                asDouble(map.get("x")),
                asDouble(map.get("y")),
                asDouble(map.get("z")),
                asLong(map.get("at")));
    }

    private static double asDouble(Object o) {
        if (o instanceof Number n) {
            return n.doubleValue();
        }
        return 0.0d;
    }

    private static long asLong(Object o) {
        if (o instanceof Number n) {
            return n.longValue();
        }
        return 0L;
    }

    private void savePlayer(UUID playerId, List<Entry> entries) {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(storeFile);
        String base = "deaths." + playerId;
        yaml.set(base, null);
        List<Map<String, Object>> history = new ArrayList<>();
        for (Entry entry : entries) {
            history.add(
                    Map.of(
                            "world", entry.worldName(),
                            "display", entry.displayName(),
                            "x", entry.x(),
                            "y", entry.y(),
                            "z", entry.z(),
                            "at", entry.diedAtMs()));
        }
        yaml.set(base + ".history", history);
        try {
            if (!plugin.getDataFolder().exists()) {
                plugin.getDataFolder().mkdirs();
            }
            yaml.save(storeFile);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to save last deaths", ex);
        }
    }
}
