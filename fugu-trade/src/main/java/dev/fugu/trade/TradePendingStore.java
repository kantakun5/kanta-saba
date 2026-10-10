package dev.fugu.trade;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Durable leftover items when inventory is full. Auto-delivered on join / reopen. Not a player-facing
 * {@code /trade mailbox} command (Core {@code /fugu claim} stays for ticket entitlements).
 */
final class TradePendingStore {
    private final File file;
    private final FileConfiguration yaml;
    private final Logger logger;

    TradePendingStore(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "pending-items.yml");
        this.logger = logger;
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    synchronized void enqueue(UUID playerId, ItemStack stack) {
        if (playerId == null || TradeSession.isEmpty(stack)) {
            return;
        }
        List<String> list = encoded(playerId);
        list.add(Base64.getEncoder().encodeToString(stack.clone().serializeAsBytes()));
        yaml.set(playerId + ".items", list);
        save();
    }

    synchronized void enqueueAll(UUID playerId, List<ItemStack> stacks) {
        if (stacks == null) {
            return;
        }
        for (ItemStack stack : stacks) {
            enqueue(playerId, stack);
        }
    }

    synchronized int size(UUID playerId) {
        return encoded(playerId).size();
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
            if (TradeSession.isEmpty(stack)) {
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
        for (Object o : raw) {
            if (o instanceof String s && !s.isBlank()) {
                out.add(s);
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
                logger.log(Level.WARNING, "pending item decode failed for " + playerId, ex);
            }
        }
        return out;
    }

    private void save() {
        try {
            yaml.save(file);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "pending-items.yml save failed", ex);
        }
    }
}
