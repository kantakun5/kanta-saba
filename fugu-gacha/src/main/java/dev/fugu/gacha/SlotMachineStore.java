package dev.fugu.gacha;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

/** Persists placed slot cabinets (seat + vanilla blocks). Displays respawn on load. */
public final class SlotMachineStore {
    public record PlacedBlock(int x, int y, int z, String material) {}

    public record Record(
            UUID id,
            UUID worldId,
            String worldName,
            int seatX,
            int seatY,
            int seatZ,
            String facing,
            List<PlacedBlock> blocks) {}

    private final File file;
    private final Logger logger;
    private final Map<UUID, Record> machines = new ConcurrentHashMap<>();

    public SlotMachineStore(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "slot-machines.yml");
        this.logger = logger;
        load();
    }

    public Collection<Record> all() {
        return List.copyOf(machines.values());
    }

    public void put(Record record) {
        machines.put(record.id(), record);
        save();
    }

    public Record remove(UUID id) {
        Record removed = machines.remove(id);
        save();
        return removed;
    }

    public void load() {
        machines.clear();
        if (!file.exists()) {
            return;
        }
        FileConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection root = yaml.getConfigurationSection("machines");
        if (root == null) {
            return;
        }
        for (String key : root.getKeys(false)) {
            ConfigurationSection sec = root.getConfigurationSection(key);
            if (sec == null) {
                continue;
            }
            try {
                UUID id = UUID.fromString(key);
                UUID worldId = UUID.fromString(sec.getString("world-uid"));
                String worldName = sec.getString("world", "world");
                List<Integer> seat = sec.getIntegerList("seat");
                if (seat.size() < 3) {
                    continue;
                }
                String facing = sec.getString("facing", "SOUTH");
                List<PlacedBlock> blocks = new ArrayList<>();
                List<Map<?, ?>> raw = sec.getMapList("blocks");
                for (Map<?, ?> map : raw) {
                    Object x = map.get("x");
                    Object y = map.get("y");
                    Object z = map.get("z");
                    Object mat = map.get("material");
                    if (x instanceof Number nx && y instanceof Number ny && z instanceof Number nz && mat != null) {
                        blocks.add(
                                new PlacedBlock(
                                        nx.intValue(),
                                        ny.intValue(),
                                        nz.intValue(),
                                        mat.toString().toUpperCase(Locale.ROOT)));
                    }
                }
                machines.put(
                        id,
                        new Record(
                                id,
                                worldId,
                                worldName,
                                seat.get(0),
                                seat.get(1),
                                seat.get(2),
                                facing,
                                List.copyOf(blocks)));
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "skip slot machine " + key, ex);
            }
        }
    }

    public void save() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (Record record : machines.values()) {
            String path = "machines." + record.id();
            yaml.set(path + ".world-uid", record.worldId().toString());
            yaml.set(path + ".world", record.worldName());
            yaml.set(path + ".seat", List.of(record.seatX(), record.seatY(), record.seatZ()));
            yaml.set(path + ".facing", record.facing());
            List<Map<String, Object>> blocks = new ArrayList<>();
            for (PlacedBlock block : record.blocks()) {
                blocks.add(
                        Map.of(
                                "x", block.x(),
                                "y", block.y(),
                                "z", block.z(),
                                "material", block.material()));
            }
            yaml.set(path + ".blocks", blocks);
        }
        try {
            yaml.save(file);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "slot-machines.yml save failed", ex);
        }
    }

    static World resolveWorld(Record record) {
        World byId = Bukkit.getWorld(record.worldId());
        if (byId != null) {
            return byId;
        }
        return Bukkit.getWorld(record.worldName());
    }

    static BlockFace facingOf(Record record) {
        try {
            return BlockFace.valueOf(record.facing());
        } catch (IllegalArgumentException ex) {
            return BlockFace.SOUTH;
        }
    }

    static Material materialOf(PlacedBlock block) {
        try {
            return Material.valueOf(block.material());
        } catch (IllegalArgumentException ex) {
            return Material.AIR;
        }
    }
}
