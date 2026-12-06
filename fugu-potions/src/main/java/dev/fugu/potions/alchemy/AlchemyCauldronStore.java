package dev.fugu.potions.alchemy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Persistent store for placed Forbidden Alchemy Cauldrons ({@code plugins/FuguPotions/alchemy-cauldrons.yml}).
 */
public final class AlchemyCauldronStore {
    public record BlockPosKey(String world, int x, int y, int z) {}

    public record CauldronEntry(BlockPosKey pos, UUID ownerUuid, long placedAtMs) {}

    private final Path file;
    private final Logger logger;
    private final Object lock = new Object();
    private final Object ioLock = new Object();
    private final Map<BlockPosKey, CauldronEntry> cauldrons = new LinkedHashMap<>();
    private final ExecutorService writeExecutor;
    private long pendingSeq;
    private long writtenSeq;
    private boolean closed;

    public AlchemyCauldronStore(JavaPlugin plugin) {
        this(plugin.getDataFolder().toPath().resolve("alchemy-cauldrons.yml"), plugin.getLogger());
    }

    public AlchemyCauldronStore(Path file, Logger logger) {
        this.file = Objects.requireNonNull(file, "file");
        this.logger = logger == null ? Logger.getLogger(AlchemyCauldronStore.class.getName()) : logger;
        this.writeExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "fugu-alchemy-cauldrons-io");
            t.setDaemon(true);
            return t;
        });
    }

    public void load() {
        synchronized (lock) {
            cauldrons.clear();
            if (!Files.exists(file)) {
                return;
            }
            try {
                String raw = Files.readString(file, StandardCharsets.UTF_8);
                YamlConfiguration yaml = new YamlConfiguration();
                yaml.loadFromString(raw);
                ConfigurationSection root = yaml.getConfigurationSection("cauldrons");
                if (root == null) {
                    return;
                }
                for (String key : root.getKeys(false)) {
                    ConfigurationSection sec = root.getConfigurationSection(key);
                    if (sec == null) {
                        continue;
                    }
                    String world = sec.getString("world");
                    if (world == null || world.isBlank() || !sec.contains("x") || !sec.contains("y") || !sec.contains("z")) {
                        continue;
                    }
                    int x = sec.getInt("x");
                    int y = sec.getInt("y");
                    int z = sec.getInt("z");
                    UUID owner = null;
                    String ownerRaw = sec.getString("owner");
                    if (ownerRaw != null && !ownerRaw.isBlank()) {
                        try {
                            owner = UUID.fromString(ownerRaw);
                        } catch (IllegalArgumentException ignored) {
                            owner = null;
                        }
                    }
                    long placedAt = sec.getLong("placed-at", 0L);
                    BlockPosKey pos = new BlockPosKey(world, x, y, z);
                    cauldrons.put(pos, new CauldronEntry(pos, owner, placedAt));
                }
            } catch (Exception ex) {
                logger.log(Level.WARNING, "Failed to load alchemy-cauldrons.yml; backing up corrupt file", ex);
                AlchemyProgressStore.backupCorruptFile(file, logger);
            }
        }
    }

    public boolean contains(String world, int x, int y, int z) {
        if (world == null) {
            return false;
        }
        synchronized (lock) {
            return cauldrons.containsKey(new BlockPosKey(world, x, y, z));
        }
    }

    public CauldronEntry get(String world, int x, int y, int z) {
        if (world == null) {
            return null;
        }
        synchronized (lock) {
            return cauldrons.get(new BlockPosKey(world, x, y, z));
        }
    }

    public void put(String world, int x, int y, int z, UUID ownerUuid) {
        Objects.requireNonNull(world, "world");
        BlockPosKey pos = new BlockPosKey(world, x, y, z);
        long seq;
        String yamlText;
        synchronized (lock) {
            cauldrons.put(pos, new CauldronEntry(pos, ownerUuid, System.currentTimeMillis()));
            seq = ++pendingSeq;
            yamlText = serializeLocked();
        }
        scheduleSave(seq, yamlText);
    }

    public boolean remove(String world, int x, int y, int z) {
        if (world == null) {
            return false;
        }
        BlockPosKey pos = new BlockPosKey(world, x, y, z);
        long seq;
        String yamlText;
        synchronized (lock) {
            if (cauldrons.remove(pos) == null) {
                return false;
            }
            seq = ++pendingSeq;
            yamlText = serializeLocked();
        }
        scheduleSave(seq, yamlText);
        return true;
    }

    public List<CauldronEntry> all() {
        synchronized (lock) {
            return new ArrayList<>(cauldrons.values());
        }
    }

    public void saveSync() {
        long seq;
        String yamlText;
        synchronized (lock) {
            seq = ++pendingSeq;
            yamlText = serializeLocked();
        }
        writeIfLatest(seq, yamlText);
    }

    public void shutdown() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
        }
        writeExecutor.shutdown();
        try {
            writeExecutor.awaitTermination(3L, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        saveSync();
    }

    private void scheduleSave(long seq, String yamlText) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            writeExecutor.execute(() -> writeIfLatest(seq, yamlText));
        }
    }

    private void writeIfLatest(long seq, String yamlText) {
        synchronized (ioLock) {
            if (seq <= writtenSeq) {
                return;
            }
            AlchemyProgressStore.writeAtomically(file, yamlText, logger);
            writtenSeq = seq;
        }
    }

    private String serializeLocked() {
        YamlConfiguration yaml = new YamlConfiguration();
        int idx = 0;
        for (CauldronEntry entry : cauldrons.values()) {
            String base = "cauldrons.c" + (idx++);
            yaml.set(base + ".world", entry.pos().world());
            yaml.set(base + ".x", entry.pos().x());
            yaml.set(base + ".y", entry.pos().y());
            yaml.set(base + ".z", entry.pos().z());
            if (entry.ownerUuid() != null) {
                yaml.set(base + ".owner", entry.ownerUuid().toString());
            }
            yaml.set(base + ".placed-at", entry.placedAtMs());
        }
        return yaml.saveToString();
    }
}
