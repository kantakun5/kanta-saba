package dev.fugu.bags;

import java.io.File;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** YAML-backed bag contents. Instance UUID is the source of truth. */
public final class BagStore {
    private final Logger logger;
    private final File storeFile;
    private final BagSnapshot.SequencedFileWriter writer;
    private final BooleanSupplier enabledCheck;
    private final Consumer<Runnable> asyncExecutor;
    private final Object snapshotLock = new Object();
    private final ConcurrentHashMap<UUID, BagInstance> bags = new ConcurrentHashMap<>();
    private long nextSeq;

    public BagStore(JavaPlugin plugin) {
        this(
                new File(plugin.getDataFolder(), "bags.yml"),
                plugin.getLogger(),
                plugin::isEnabled,
                task -> Bukkit.getScheduler().runTaskAsynchronously(plugin, task));
    }

    BagStore(File storeFile, Logger logger) {
        this(storeFile, logger, () -> false, Runnable::run);
    }

    BagStore(
            File storeFile,
            Logger logger,
            BooleanSupplier enabledCheck,
            Consumer<Runnable> asyncExecutor) {
        this.storeFile = Objects.requireNonNull(storeFile, "storeFile");
        this.logger = logger == null ? Logger.getLogger(BagStore.class.getName()) : logger;
        this.enabledCheck = enabledCheck == null ? () -> false : enabledCheck;
        this.asyncExecutor = asyncExecutor == null ? Runnable::run : asyncExecutor;
        this.writer = new BagSnapshot.SequencedFileWriter(storeFile.toPath());
        load();
    }

    public BagInstance create(BagRarity rarity) {
        UUID id = UUID.randomUUID();
        BagInstance instance = new BagInstance(id, rarity);
        bags.put(id, instance);
        saveAsync();
        return instance;
    }

    public BagInstance get(UUID id) {
        return id == null ? null : bags.get(id);
    }

    public void remove(UUID id) {
        if (id != null) {
            bags.remove(id);
        }
    }

    /** Permanently removes {@code id} from memory and persists the updated store atomically. */
    public boolean deleteInstance(UUID id) {
        if (id == null) {
            return false;
        }
        BagInstance removed = bags.remove(id);
        if (removed == null) {
            return false;
        }
        saveAsync();
        return true;
    }

    public BagInstance getOrMissing(UUID id, BagRarity fallback) {
        if (id == null) {
            return null;
        }
        return bags.computeIfAbsent(id, key -> new BagInstance(key, fallback == null ? BagRarity.COMMON : fallback));
    }

    public void saveAsync() {
        BagSnapshot.StoreSnapshot snapshot = captureSnapshot();
        if (!enabledCheck.getAsBoolean()) {
            writeSnapshot(snapshot);
            return;
        }
        asyncExecutor.accept(() -> writeSnapshot(snapshot));
    }

    public void saveSync() {
        BagSnapshot.StoreSnapshot snapshot = captureSnapshot();
        writeSnapshot(snapshot);
    }

    /**
     * Builds an immutable, already-encoded snapshot on the calling (main) thread so async IO
     * never touches mutable {@link BagInstance}, {@link BagSlot}, or Bukkit {@link ItemStack} state.
     */
    private BagSnapshot.StoreSnapshot captureSnapshot() {
        synchronized (snapshotLock) {
            long seq = ++nextSeq;
            List<BagSnapshot.BagRecord> records = new ArrayList<>(bags.size());
            for (BagInstance bag : bags.values()) {
                if (bag == null || bag.id() == null) {
                    continue;
                }
                List<BagSnapshot.SlotRecord> slots = new ArrayList<>();
                for (int i = 0; i < bag.slotCount(); i++) {
                    BagSlot slot = bag.slot(i);
                    if (slot == null || slot.isEmpty()) {
                        continue;
                    }
                    String encoded = encode(slot.prototype());
                    if (!encoded.isEmpty()) {
                        slots.add(new BagSnapshot.SlotRecord(i, slot.count(), encoded));
                    }
                }
                records.add(
                        new BagSnapshot.BagRecord(
                                bag.id(),
                                bag.rarity(),
                                bag.generation(),
                                bag.revision(),
                                bag.lock(),
                                bag.lockReason(),
                                slots));
            }
            records.sort(Comparator.comparing(record -> record.id().toString()));
            return new BagSnapshot.StoreSnapshot(seq, records);
        }
    }

    private void writeSnapshot(BagSnapshot.StoreSnapshot snapshot) {
        try {
            writer.writeIfNewer(snapshot.sequence(), () -> BagSnapshot.renderYaml(snapshot));
        } catch (Exception ex) {
            logger.log(Level.WARNING, "Failed to save bags.yml", ex);
        }
    }

    private void load() {
        if (!storeFile.exists()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(storeFile);
        ConfigurationSection root = yaml.getConfigurationSection("bags");
        if (root == null) {
            return;
        }
        for (String idStr : root.getKeys(false)) {
            try {
                UUID id = UUID.fromString(idStr);
                ConfigurationSection sec = root.getConfigurationSection(idStr);
                if (sec == null) {
                    continue;
                }
                BagRarity rarity = BagRarity.parse(sec.getString("rarity")).orElse(BagRarity.COMMON);
                int generation = sec.getInt("generation", 0);
                long revision = sec.getLong("revision", 0L);
                BagInstance instance = new BagInstance(id, rarity, generation, revision);
                String lockName = sec.getString("lock", "NONE");
                if ("ESCROW".equals(lockName)) {
                    instance.lockEscrow();
                }
                ConfigurationSection slots = sec.getConfigurationSection("slots");
                if (slots != null) {
                    for (String key : slots.getKeys(false)) {
                        int index = Integer.parseInt(key);
                        ConfigurationSection row = slots.getConfigurationSection(key);
                        if (row == null) {
                            continue;
                        }
                        long count = row.getLong("count");
                        ItemStack proto = decode(row.getString("item-bytes"));
                        instance.setSlot(index, proto, count);
                    }
                }
                bags.put(id, instance);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "Skipping corrupt bag " + idStr, ex);
            }
        }
    }

    private static String encode(ItemStack stack) {
        if (stack == null || BagCurseRules.isAir(stack.getType())) {
            return "";
        }
        return Base64.getEncoder().encodeToString(stack.serializeAsBytes());
    }

    private static ItemStack decode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ItemStack.deserializeBytes(Base64.getDecoder().decode(raw));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    Map<UUID, BagInstance> snapshot() {
        return Map.copyOf(bags);
    }
}
