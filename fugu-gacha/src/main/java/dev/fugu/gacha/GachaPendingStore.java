package dev.fugu.gacha;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Pending gacha prizes / tickets when inventory is full (no ground drop — D-027 delivery).
 * Uses crash-atomic per-item tokens + Player PDC + {@code player.saveData()} before YAML removal (P-010).
 * Deliver with {@code /gacha claim}.
 */
public final class GachaPendingStore {
    record PendingEntry(String token, ItemStack stack) {}

    interface ItemCodec {
        void write(ConfigurationSection section, String key, ItemStack stack);

        ItemStack read(ConfigurationSection section, String key);

        ItemCodec BUKKIT =
                new ItemCodec() {
                    @Override
                    public void write(ConfigurationSection section, String key, ItemStack stack) {
                        section.set(key, stack.clone());
                    }

                    @Override
                    public ItemStack read(ConfigurationSection section, String key) {
                        Object raw = section.get(key);
                        if (raw instanceof ItemStack stack && !stack.getType().isAir()) {
                            return stack.clone();
                        }
                        return null;
                    }
                };
    }

    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;
    private final ItemCodec codec;
    private final BooleanSupplier saveHook;
    private final Map<UUID, List<PendingEntry>> byPlayer = new LinkedHashMap<>();

    public GachaPendingStore(File dataFolder, Logger logger) {
        this(dataFolder, logger, ItemCodec.BUKKIT, null);
    }

    GachaPendingStore(File dataFolder, Logger logger, ItemCodec codec, BooleanSupplier saveHook) {
        this.file = new File(Objects.requireNonNull(dataFolder), "pending-prizes.yml");
        this.logger = Objects.requireNonNull(logger);
        this.codec = Objects.requireNonNull(codec);
        this.saveHook = saveHook;
        this.yaml = YamlConfiguration.loadConfiguration(file);
        loadAll();
    }

    public synchronized boolean enqueue(UUID playerId, ItemStack stack) {
        return enqueue(playerId, UUID.randomUUID().toString(), stack);
    }

    synchronized boolean enqueue(UUID playerId, String token, ItemStack stack) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(stack, "stack");
        if (stack.getType().isAir() || stack.getAmount() <= 0) {
            return true;
        }
        String cleanToken =
                token == null || token.isBlank() ? UUID.randomUUID().toString() : token;
        List<PendingEntry> list = byPlayer.computeIfAbsent(playerId, ignored -> new ArrayList<>());
        for (PendingEntry existing : list) {
            if (existing.token().equals(cleanToken)) {
                return true;
            }
        }
        List<PendingEntry> snapshot = new ArrayList<>(list);
        list.add(new PendingEntry(cleanToken, stack.clone()));
        writePlayerEntries(playerId, list);
        if (!saveAtomic()) {
            if (snapshot.isEmpty()) {
                byPlayer.remove(playerId);
            } else {
                byPlayer.put(playerId, snapshot);
            }
            writePlayerEntries(playerId, snapshot);
            return false;
        }
        return true;
    }

    public synchronized int size(UUID playerId) {
        List<PendingEntry> entries = byPlayer.get(playerId);
        return entries == null ? 0 : entries.size();
    }

    synchronized boolean hasToken(UUID playerId, String token) {
        if (playerId == null || token == null || token.isBlank()) {
            return false;
        }
        List<PendingEntry> entries = byPlayer.get(playerId);
        if (entries == null) {
            return false;
        }
        for (PendingEntry entry : entries) {
            if (token.equals(entry.token())) {
                return true;
            }
        }
        return false;
    }

    synchronized List<PendingEntry> entries(UUID playerId) {
        List<PendingEntry> entries = byPlayer.get(playerId);
        return entries == null ? List.of() : List.copyOf(entries);
    }

    /**
     * Crash-atomic delivery: checks PDC token first (cleans YAML without re-adding if already
     * persisted), otherwise adds item, records token in PDC, flushes {@code player.saveData()},
     * and only removes the entry from YAML after {@code saveData()} succeeds.
     */
    public synchronized int deliver(Player player) {
        if (player == null) {
            return 0;
        }
        UUID id = player.getUniqueId();
        List<PendingEntry> current = byPlayer.get(id);
        if (current == null || current.isEmpty()) {
            return 0;
        }
        List<PendingEntry> snapshot = new ArrayList<>(current);
        int delivered = 0;
        for (PendingEntry entry : snapshot) {
            if (entry.stack() == null || entry.stack().getType().isAir()) {
                removeEntry(id, entry.token());
                continue;
            }
            GachaDeliveryMarker.DeliveryOutcome outcome =
                    GachaDeliveryMarker.deliverOnceCrashAtomic(
                            player,
                            entry.token(),
                            entry.stack(),
                            () -> removeEntry(id, entry.token()),
                            logger);
            switch (outcome) {
                case DELIVERED -> delivered++;
                case ALREADY_DELIVERED_CLEANED, NO_FIT -> {
                    // ALREADY_DELIVERED_CLEANED: YAML cleaned without re-adding; NO_FIT: try next entry
                }
                case SAVE_DATA_FAILED, YAML_CLEANUP_FAILED -> {
                    return delivered;
                }
            }
        }
        return delivered;
    }

    private synchronized boolean removeEntry(UUID playerId, String token) {
        List<PendingEntry> current = byPlayer.get(playerId);
        if (current == null) {
            return true;
        }
        List<PendingEntry> before = new ArrayList<>(current);
        List<PendingEntry> next = new ArrayList<>(current.size());
        for (PendingEntry entry : current) {
            if (!entry.token().equals(token)) {
                next.add(entry);
            }
        }
        writePlayerEntries(playerId, next);
        if (!saveAtomic()) {
            writePlayerEntries(playerId, before);
            return false;
        }
        if (next.isEmpty()) {
            byPlayer.remove(playerId);
        } else {
            byPlayer.put(playerId, next);
        }
        return true;
    }

    public void save() {
        saveAtomic();
    }

    public synchronized boolean saveAtomic() {
        if (saveHook != null && !saveHook.getAsBoolean()) {
            return false;
        }
        return GachaAtomicYaml.save(file, yaml, logger, "pending-prizes.yml");
    }

    private void loadAll() {
        byPlayer.clear();
        for (String key : yaml.getKeys(false)) {
            UUID playerId;
            try {
                playerId = UUID.fromString(key);
            } catch (IllegalArgumentException ex) {
                continue;
            }
            ConfigurationSection playerSec = yaml.getConfigurationSection(key);
            if (playerSec == null) {
                continue;
            }
            List<PendingEntry> loaded = new ArrayList<>();
            ConfigurationSection entriesSec = playerSec.getConfigurationSection("entries");
            if (entriesSec != null) {
                for (String entryKey : entriesSec.getKeys(false)) {
                    ConfigurationSection row = entriesSec.getConfigurationSection(entryKey);
                    if (row == null) {
                        continue;
                    }
                    String token = row.getString("token", entryKey);
                    ItemStack stack = codec.read(row, "item");
                    if (token != null && !token.isBlank() && stack != null && !stack.getType().isAir()) {
                        loaded.add(new PendingEntry(token, stack));
                    }
                }
            }
            List<?> legacy = playerSec.getList("items");
            if (legacy != null) {
                int idx = 0;
                for (Object o : legacy) {
                    if (o instanceof ItemStack stack && !stack.getType().isAir()) {
                        loaded.add(
                                new PendingEntry(
                                        "legacy-" + playerId + "-" + idx, stack.clone()));
                    }
                    idx++;
                }
            }
            if (!loaded.isEmpty()) {
                byPlayer.put(playerId, loaded);
            }
        }
    }

    private void writePlayerEntries(UUID playerId, List<PendingEntry> entries) {
        String base = playerId.toString();
        yaml.set(base, null);
        if (entries == null || entries.isEmpty()) {
            return;
        }
        ConfigurationSection entriesSec = yaml.createSection(base + ".entries");
        for (PendingEntry entry : entries) {
            String secKey = entry.token().replace('.', '_');
            ConfigurationSection row = entriesSec.createSection(secKey);
            row.set("token", entry.token());
            codec.write(row, "item", entry.stack());
        }
    }
}
