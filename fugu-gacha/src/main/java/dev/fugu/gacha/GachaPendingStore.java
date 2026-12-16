package dev.fugu.gacha;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Pending gacha prizes / tickets when inventory is full (no ground drop — D-027 delivery).
 * Deliver with {@code /gacha claim}.
 */
public final class GachaPendingStore {
    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;

    public GachaPendingStore(File dataFolder, Logger logger) {
        this.file = new File(Objects.requireNonNull(dataFolder), "pending-prizes.yml");
        this.logger = Objects.requireNonNull(logger);
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    public synchronized void enqueue(UUID playerId, ItemStack stack) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(stack, "stack");
        String path = playerId + ".items";
        List<ItemStack> list = new ArrayList<>(yaml.getList(path) == null ? List.of() : cast(yaml.getList(path)));
        list.add(stack.clone());
        yaml.set(path, list);
        save();
    }

    public synchronized int size(UUID playerId) {
        List<?> raw = yaml.getList(playerId + ".items");
        return raw == null ? 0 : raw.size();
    }

    /** Deliver as many pending items as fit; returns count delivered. */
    public synchronized int deliver(Player player) {
        UUID id = player.getUniqueId();
        String path = id + ".items";
        List<ItemStack> list = new ArrayList<>(cast(yaml.getList(path)));
        if (list.isEmpty()) {
            return 0;
        }
        int delivered = 0;
        List<ItemStack> remain = new ArrayList<>();
        for (ItemStack stack : list) {
            if (stack == null || stack.getType().isAir()) {
                continue;
            }
            if (!InventoryFit.canFit(player.getInventory(), stack)) {
                remain.add(stack);
                continue;
            }
            var leftover = player.getInventory().addItem(stack);
            if (leftover.isEmpty()) {
                delivered++;
            } else {
                remain.addAll(leftover.values());
            }
        }
        if (remain.isEmpty()) {
            yaml.set(path, null);
        } else {
            yaml.set(path, remain);
        }
        save();
        return delivered;
    }

    public synchronized void save() {
        if (file.getParentFile() != null
                && new File(file.getParentFile(), "gacha-ledger.db").isFile()) {
            return; // migrated to ledger entitlements; do not recreate legacy YAML
        }
        try {
            yaml.save(file);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "pending-prizes.yml save failed", ex);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<ItemStack> cast(List<?> raw) {
        if (raw == null) {
            return List.of();
        }
        List<ItemStack> out = new ArrayList<>();
        for (Object o : raw) {
            if (o instanceof ItemStack stack) {
                out.add(stack);
            }
        }
        return out;
    }
}
