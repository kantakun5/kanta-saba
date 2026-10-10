package dev.fugu.auction;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Leftover auction items when the inventory is full or the player is offline.
 * Core {@code /fugu claim} only accepts material+count payloads, so enchanted stacks stay here
 * and are handed back on join (same approach as FuguTrade).
 */
final class AuctionPendingStore {
    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;

    AuctionPendingStore(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "pending-items.yml");
        this.logger = logger;
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    synchronized void enqueue(UUID playerId, ItemStack stack) {
        if (playerId == null || stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return;
        }
        List<String> list = encoded(playerId);
        list.add(Base64.getEncoder().encodeToString(stack.clone().serializeAsBytes()));
        yaml.set(playerId + ".items", list);
        save();
    }

    synchronized int deliver(Player player) {
        UUID id = player.getUniqueId();
        List<ItemStack> list = decode(id);
        if (list.isEmpty()) {
            return 0;
        }
        int delivered = 0;
        List<String> remain = new ArrayList<>();
        for (ItemStack stack : list) {
            if (stack == null || stack.getType().isAir()) {
                continue;
            }
            var leftover = player.getInventory().addItem(stack);
            if (leftover.isEmpty()) {
                delivered++;
            } else {
                for (ItemStack left : leftover.values()) {
                    remain.add(Base64.getEncoder().encodeToString(left.clone().serializeAsBytes()));
                }
            }
        }
        if (remain.isEmpty()) {
            yaml.set(id.toString(), null);
        } else {
            yaml.set(id + ".items", remain);
        }
        save();
        return delivered;
    }

    private List<String> encoded(UUID playerId) {
        List<String> out = new ArrayList<>();
        List<?> raw = yaml.getList(playerId + ".items");
        if (raw == null) {
            return out;
        }
        for (Object item : raw) {
            if (item instanceof String text && !text.isBlank()) {
                out.add(text);
            }
        }
        return out;
    }

    private List<ItemStack> decode(UUID playerId) {
        List<ItemStack> out = new ArrayList<>();
        for (String encoded : encoded(playerId)) {
            try {
                out.add(ItemStack.deserializeBytes(Base64.getDecoder().decode(encoded)));
            } catch (RuntimeException ex) {
                logger.warning("auction pending item decode failed player=" + playerId);
            }
        }
        return out;
    }

    private void save() {
        try {
            yaml.save(file);
        } catch (IOException ex) {
            logger.warning("auction pending-items.yml save failed");
        }
    }
}
