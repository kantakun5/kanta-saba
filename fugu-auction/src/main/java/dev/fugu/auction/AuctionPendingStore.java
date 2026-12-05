package dev.fugu.auction;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/**
 * Leftover auction items when the inventory is full or the player is offline.
 * Core {@code /fugu claim} only accepts material+count payloads, so enchanted stacks stay here
 * and are handed back on join (same approach as FuguTrade).
 */
final class AuctionPendingStore {
    record DeliverOutcome(int delivered, List<String> remain) {}

    private final File file;
    private final YamlConfiguration yaml;
    private final Logger logger;

    AuctionPendingStore(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "pending-items.yml");
        this.logger = logger;
        this.yaml = new YamlConfiguration();
        loadInitial();
    }

    private void loadInitial() {
        if (!file.exists()) {
            return;
        }
        try {
            yaml.load(file);
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            logger.warning("auction pending-items.yml unreadable; preserving backup");
            backupCorrupt();
        }
    }

    private void backupCorrupt() {
        try {
            Path src = file.toPath();
            Path backup =
                    src.resolveSibling(
                            file.getName() + ".corrupt-" + System.currentTimeMillis());
            Files.move(src, backup, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            logger.warning("auction pending-items.yml corrupt backup failed");
        }
    }

    synchronized boolean enqueue(UUID playerId, ItemStack stack) {
        if (playerId == null || stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return false;
        }
        String encodedItem = Base64.getEncoder().encodeToString(stack.clone().serializeAsBytes());
        return enqueueRawBatch(Map.of(playerId, List.of(encodedItem)));
    }

    synchronized boolean enqueueRawBatch(Map<UUID, List<String>> batch) {
        if (batch == null || batch.isEmpty()) {
            return true;
        }
        List<Runnable> rollbacks = new ArrayList<>();
        for (Map.Entry<UUID, List<String>> entry : batch.entrySet()) {
            UUID playerId = entry.getKey();
            List<String> items = entry.getValue();
            if (playerId == null || items == null || items.isEmpty()) {
                continue;
            }
            List<String> before = encoded(playerId);
            List<String> updated = new ArrayList<>(before);
            for (String item : items) {
                if (item != null && !item.isBlank()) {
                    updated.add(item);
                }
            }
            if (updated.size() == before.size()) {
                continue;
            }
            yaml.set(playerId + ".items", updated);
            rollbacks.add(
                    () -> {
                        if (before.isEmpty()) {
                            yaml.set(playerId.toString(), null);
                        } else {
                            yaml.set(playerId + ".items", before);
                        }
                    });
        }
        if (rollbacks.isEmpty()) {
            return true;
        }
        if (!save()) {
            for (Runnable undo : rollbacks) {
                undo.run();
            }
            return false;
        }
        return true;
    }

    synchronized int size(UUID playerId) {
        return playerId == null ? 0 : encoded(playerId).size();
    }

    synchronized List<String> encodedSnapshot(UUID playerId) {
        return playerId == null ? List.of() : List.copyOf(encoded(playerId));
    }

    synchronized int deliver(Player player) {
        if (player == null || !player.isOnline() || player.isDead()) {
            return 0;
        }
        UUID id = player.getUniqueId();
        return deliverSelectedRaw(
                id,
                rawItems -> selectFittingForInventory(player, id, rawItems),
                rawItems -> {
                    int delivered = 0;
                    List<String> remain = new ArrayList<>();
                    for (int i = 0; i < rawItems.size(); i++) {
                        String raw = rawItems.get(i);
                        ItemStack stack;
                        try {
                            stack =
                                    ItemStack.deserializeBytes(
                                            Base64.getDecoder().decode(raw));
                        } catch (RuntimeException ex) {
                            logger.warning("auction pending item decode failed player=" + id);
                            remain.add(raw);
                            continue;
                        }
                        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
                            continue;
                        }
                        try {
                            var leftover = player.getInventory().addItem(stack);
                            if (leftover.isEmpty()) {
                                delivered++;
                            } else {
                                for (ItemStack left : leftover.values()) {
                                    if (left != null && !left.getType().isAir() && left.getAmount() > 0) {
                                        remain.add(
                                                Base64.getEncoder()
                                                        .encodeToString(
                                                                left.clone().serializeAsBytes()));
                                    }
                                }
                            }
                        } catch (RuntimeException ex) {
                            for (int j = i; j < rawItems.size(); j++) {
                                remain.add(rawItems.get(j));
                            }
                            throw ex;
                        }
                    }
                    return new DeliverOutcome(delivered, remain);
                });
    }

    private List<Integer> selectFittingForInventory(
            Player player, UUID playerId, List<String> rawItems) {
        List<Integer> candidateRawIdx = new ArrayList<>();
        List<ItemStack> candidates = new ArrayList<>();
        for (int i = 0; i < rawItems.size(); i++) {
            String raw = rawItems.get(i);
            ItemStack stack;
            try {
                stack = ItemStack.deserializeBytes(Base64.getDecoder().decode(raw));
            } catch (RuntimeException ex) {
                logger.warning(
                        "auction pending item decode failed during fit check player=" + playerId);
                continue;
            }
            if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
                continue;
            }
            candidateRawIdx.add(i);
            candidates.add(stack);
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        ItemStack[] storage = player.getInventory().getStorageContents();
        List<Integer> fitIdx =
                AuctionLogic.selectFittableIndices(
                        storage,
                        candidates,
                        s -> s == null || s.getType().isAir() || s.getAmount() <= 0,
                        (a, b) -> a != null && b != null && a.isSimilar(b),
                        ItemStack::getAmount,
                        s -> Math.max(1, s.getMaxStackSize()));
        List<Integer> out = new ArrayList<>(fitIdx.size());
        for (int idx : fitIdx) {
            out.add(candidateRawIdx.get(idx));
        }
        return out;
    }

    synchronized int deliverRaw(UUID playerId, Function<List<String>, DeliverOutcome> deliverFn) {
        return deliverSelectedRaw(playerId, null, deliverFn);
    }

    synchronized int deliverSelectedRaw(
            UUID playerId,
            Function<List<String>, List<Integer>> selectorFn,
            Function<List<String>, DeliverOutcome> deliverFn) {
        if (playerId == null || deliverFn == null) {
            return 0;
        }
        List<String> snapshot = encoded(playerId);
        if (snapshot.isEmpty()) {
            return 0;
        }
        List<Integer> selectedIndices;
        if (selectorFn == null) {
            selectedIndices = new ArrayList<>(snapshot.size());
            for (int i = 0; i < snapshot.size(); i++) {
                selectedIndices.add(i);
            }
        } else {
            selectedIndices = selectorFn.apply(List.copyOf(snapshot));
            if (selectedIndices == null || selectedIndices.isEmpty()) {
                return 0;
            }
        }
        Set<Integer> selectedSet = new HashSet<>();
        List<String> toDeliver = new ArrayList<>();
        for (Integer idx : selectedIndices) {
            if (idx != null && idx >= 0 && idx < snapshot.size() && selectedSet.add(idx)) {
                toDeliver.add(snapshot.get(idx));
            }
        }
        if (toDeliver.isEmpty()) {
            return 0;
        }
        List<String> keptUnselected = new ArrayList<>();
        for (int i = 0; i < snapshot.size(); i++) {
            if (!selectedSet.contains(i)) {
                keptUnselected.add(snapshot.get(i));
            }
        }
        // Persist removal of deliverable items BEFORE granting so a crash cannot duplicate stacks.
        if (keptUnselected.isEmpty()) {
            yaml.set(playerId.toString(), null);
        } else {
            yaml.set(playerId + ".items", keptUnselected);
        }
        if (!save()) {
            yaml.set(playerId + ".items", snapshot);
            return 0;
        }
        final DeliverOutcome outcome;
        try {
            outcome = deliverFn.apply(List.copyOf(toDeliver));
        } catch (RuntimeException ex) {
            logger.log(
                    Level.SEVERE,
                    "auction pending delivery threw exception; restoring items player=" + playerId,
                    ex);
            List<String> restore = new ArrayList<>(toDeliver);
            restore.addAll(encoded(playerId));
            yaml.set(playerId + ".items", restore);
            if (!save()) {
                logger.severe(
                        "auction pending-items.yml restore save failed after exception player="
                                + playerId
                                + " count="
                                + restore.size());
            }
            return 0;
        }
        List<String> remain =
                outcome == null || outcome.remain() == null
                        ? List.of()
                        : outcome.remain().stream().filter(s -> s != null && !s.isBlank()).toList();
        if (!remain.isEmpty()) {
            List<String> combined = new ArrayList<>(remain);
            combined.addAll(encoded(playerId));
            yaml.set(playerId + ".items", combined);
            if (!save()) {
                logger.severe(
                        "auction pending-items.yml re-enqueue save failed player="
                                + playerId
                                + " count="
                                + combined.size());
            }
        }
        return outcome == null ? 0 : Math.max(0, outcome.delivered());
    }

    static int freeSpaceFor(Inventory inv, ItemStack template) {
        if (inv == null || template == null) {
            return 0;
        }
        int max = Math.max(1, template.getMaxStackSize());
        ItemStack[] contents = inv.getStorageContents();
        if (contents == null) {
            contents = inv.getContents();
        }
        if (contents == null) {
            return 0;
        }
        int free = 0;
        for (ItemStack slot : contents) {
            if (slot == null || slot.getType().isAir() || slot.getAmount() <= 0) {
                free += max;
            } else if (slot.isSimilar(template)) {
                free += Math.max(0, max - slot.getAmount());
            }
        }
        return free;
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

    private boolean save() {
        Path target = file.toPath();
        Path dir = target.toAbsolutePath().getParent();
        if (dir == null) {
            logger.warning("auction pending-items.yml has no parent directory");
            return false;
        }
        try {
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, "pending-items.yml.", ".tmp");
            try {
                yaml.save(tmp.toFile());
                try {
                    Files.move(
                            tmp,
                            target,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return true;
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException ex) {
            logger.warning("auction pending-items.yml save failed");
            return false;
        }
    }
}
