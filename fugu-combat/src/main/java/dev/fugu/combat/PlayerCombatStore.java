package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Player combat state in plugins/FuguCombat/players.yml. Atomic replace on save. */
public final class PlayerCombatStore {
    private final JavaPlugin plugin;
    private final File file;
    private final Map<UUID, CombatPlayer> players = new LinkedHashMap<>();
    private volatile boolean dirty;

    public PlayerCombatStore(JavaPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "players.yml");
    }

    public synchronized void load() {
        players.clear();
        if (!file.isFile()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection section = yaml.getConfigurationSection("players");
        if (section == null) {
            return;
        }
        for (String key : section.getKeys(false)) {
            UUID id;
            try {
                id = UUID.fromString(key);
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            ConfigurationSection row = section.getConfigurationSection(key);
            if (row == null) {
                continue;
            }
            CombatPlayer player = new CombatPlayer(id);
            CombatJob.fromId(row.getString("job", "")).ifPresent(player::job);
            player.souls(row.getInt("souls", 0));
            player.passivePoints(row.getInt("passive-points", 0));
            player.proofs(row.getInt("proofs", 0));
            for (String passive : row.getStringList("passives")) {
                player.unlockPassive(passive);
            }
            List<String> loadout = row.getStringList("loadout");
            player.ensureLoadout();
            for (int i = 0; i < Math.min(6, loadout.size()); i++) {
                player.setLoadoutSlot(i, loadout.get(i));
            }
            player.pity(row.getInt("pity", 0));
            player.firstClear(row.getBoolean("first-clear", false));
            players.put(id, player);
        }
    }

    public synchronized CombatPlayer getOrCreate(Player player) {
        return players.computeIfAbsent(player.getUniqueId(), CombatPlayer::new);
    }

    public synchronized CombatPlayer getOrCreate(UUID id) {
        return players.computeIfAbsent(id, CombatPlayer::new);
    }

    public synchronized CombatPlayer get(UUID id) {
        return players.get(id);
    }

    /**
     * Saved job of one player, or {@code null} when there is no saved row.
     *
     * <p>Reads the in-memory cache only (no YAML reload, no {@code Player} lookup) so TAB can ask
     * once per snapshot. Does not create a row.
     */
    public synchronized CombatJob jobOf(UUID id) {
        if (id == null) {
            return null;
        }
        CombatPlayer data = players.get(id);
        return data == null ? null : data.job();
    }

    public synchronized void save(Player player) {
        if (player == null) {
            return;
        }
        save(players.computeIfAbsent(player.getUniqueId(), CombatPlayer::new));
    }

    /** Marks the in-memory row dirty. The scheduler flushes every 20s and on quit. */
    public synchronized void save(CombatPlayer player) {
        if (player == null) {
            return;
        }
        players.put(player.playerId(), player);
        dirty = true;
    }

    public synchronized void flush() {
        if (dirty) {
            saveAll();
        }
    }

    public synchronized void saveAll() {
        dirty = false;
        YamlConfiguration yaml = new YamlConfiguration();
        for (CombatPlayer player : players.values()) {
            String base = "players." + player.playerId() + ".";
            yaml.set(base + "job", player.job() == null ? "" : player.job().id());
            yaml.set(base + "souls", player.souls());
            yaml.set(base + "passive-points", player.passivePoints());
            yaml.set(base + "proofs", player.proofs());
            yaml.set(base + "passives", List.copyOf(player.passives()));
            player.ensureLoadout();
            yaml.set(base + "loadout", List.copyOf(player.loadout()));
            yaml.set(base + "pity", player.pity());
            yaml.set(base + "first-clear", player.firstClear());
        }
        try {
            if (!plugin.getDataFolder().exists()) {
                plugin.getDataFolder().mkdirs();
            }
            Path target = file.toPath();
            Path temp = target.resolveSibling(file.getName() + ".tmp");
            yaml.save(temp.toFile());
            try {
                Files.move(
                        temp,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            plugin.getLogger().warning("FuguCombat players.yml save failed: " + ex.getMessage());
        }
    }
}
