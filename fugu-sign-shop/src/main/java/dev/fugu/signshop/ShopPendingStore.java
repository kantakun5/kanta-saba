package dev.fugu.signshop;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Durable fallback queue for sign-shop items when async /fugu claim mail cannot complete
 * (offline/dead buyer or Core unavailable). Never drops to the public floor.
 */
final class ShopPendingStore {
    record DeliverOutcome(int deliveredCount, List<String> remainingEncoded) {}

    private final File file;
    private final File backupFile;
    private final YamlConfiguration yaml;
    private final Logger logger;

    ShopPendingStore(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "pending-items.yml");
        this.backupFile = new File(dataFolder, "pending-items.yml.bak");
        this.logger = logger;
        this.yaml = loadOrPreserveCorrupt(file, backupFile, logger);
    }

    private static YamlConfiguration loadOrPreserveCorrupt(
            File file, File backupFile, Logger logger) {
        if (!file.isFile()) {
            if (backupFile.isFile()) {
                try {
                    return ShopYamlFile.read(backupFile);
                } catch (Exception ex) {
                    logger.log(Level.WARNING, "sign-shop pending backup unreadable", ex);
                }
            }
            return new YamlConfiguration();
        }
        try {
            return ShopYamlFile.read(file);
        } catch (Exception ex) {
            logger.log(
                    Level.WARNING,
                    "sign-shop pending-items.yml unreadable; preserving corrupt copy", ex);
            try {
                Path src = file.toPath();
                Path corrupt =
                        src.resolveSibling(
                                file.getName() + ".corrupt-" + System.currentTimeMillis());
                Files.move(src, corrupt, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException moveEx) {
                logger.log(Level.WARNING, "sign-shop corrupt pending backup move failed", moveEx);
            }
            return new YamlConfiguration();
        }
    }

    synchronized boolean enqueue(UUID playerId, ItemStack stack) {
        if (playerId == null || stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return false;
        }
        String encoded = Base64.getEncoder().encodeToString(stack.clone().serializeAsBytes());
        return enqueueRawBatch(Map.of(playerId, List.of(encoded)));
    }

    synchronized boolean enqueueRawBatch(Map<UUID, List<String>> batch) {
        if (batch == null || batch.isEmpty()) {
            return true;
        }
        Map<UUID, List<String>> before = new LinkedHashMap<>();
        boolean changed = false;
        for (Map.Entry<UUID, List<String>> e : batch.entrySet()) {
            UUID playerId = e.getKey();
            List<String> additions = e.getValue();
            if (playerId == null || additions == null || additions.isEmpty()) {
                continue;
            }
            List<String> prev = encoded(playerId);
            before.put(playerId, new ArrayList<>(prev));
            List<String> next = new ArrayList<>(prev);
            for (String item : additions) {
                if (item != null && !item.isBlank()) {
                    next.add(item);
                    changed = true;
                }
            }
            yaml.set(playerId + ".items", next);
        }
        if (!changed) {
            return true;
        }
        if (!save()) {
            for (Map.Entry<UUID, List<String>> prev : before.entrySet()) {
                if (prev.getValue().isEmpty()) {
                    yaml.set(prev.getKey().toString(), null);
                } else {
                    yaml.set(prev.getKey() + ".items", prev.getValue());
                }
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
                            stack = ItemStack.deserializeBytes(Base64.getDecoder().decode(raw));
                        } catch (RuntimeException ex) {
                            logger.log(Level.WARNING, "sign-shop pending decode failed player=" + id, ex);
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
                                                        .encodeToString(left.clone().serializeAsBytes()));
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
                logger.log(
                        Level.WARNING,
                        "sign-shop pending decode failed during fit check player=" + playerId,
                        ex);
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
                selectFittableIndices(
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

    synchronized int deliverSelectedRaw(
            UUID playerId,
            Function<List<String>, List<Integer>> selectorFn,
            Function<List<String>, DeliverOutcome> deliverFn) {
        if (playerId == null || deliverFn == null) {
            return 0;
        }
        List<String> list = encoded(playerId);
        if (list.isEmpty()) {
            return 0;
        }
        List<Integer> selectedIndices;
        if (selectorFn == null) {
            selectedIndices = new ArrayList<>(list.size());
            for (int i = 0; i < list.size(); i++) {
                selectedIndices.add(i);
            }
        } else {
            selectedIndices = selectorFn.apply(List.copyOf(list));
            if (selectedIndices == null || selectedIndices.isEmpty()) {
                return 0;
            }
        }
        Set<Integer> selectedSet = new HashSet<>();
        List<String> toDeliver = new ArrayList<>();
        for (Integer idx : selectedIndices) {
            if (idx != null && idx >= 0 && idx < list.size() && selectedSet.add(idx)) {
                toDeliver.add(list.get(idx));
            }
        }
        if (toDeliver.isEmpty()) {
            return 0;
        }
        List<String> keptUnselected = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            if (!selectedSet.contains(i)) {
                keptUnselected.add(list.get(i));
            }
        }
        if (keptUnselected.isEmpty()) {
            yaml.set(playerId.toString(), null);
        } else {
            yaml.set(playerId + ".items", keptUnselected);
        }
        if (!save()) {
            yaml.set(playerId + ".items", list);
            return 0;
        }
        final DeliverOutcome outcome;
        try {
            outcome = deliverFn.apply(List.copyOf(toDeliver));
        } catch (RuntimeException ex) {
            logger.log(
                    Level.SEVERE,
                    "sign-shop pending delivery threw; restoring items player=" + playerId,
                    ex);
            List<String> restore = new ArrayList<>(toDeliver);
            restore.addAll(encoded(playerId));
            yaml.set(playerId + ".items", restore);
            if (!save()) {
                logger.severe(
                        "sign-shop pending-items.yml restore save failed player="
                                + playerId
                                + " count="
                                + restore.size());
            }
            return 0;
        }
        List<String> remain =
                outcome == null || outcome.remainingEncoded() == null
                        ? List.of()
                        : outcome.remainingEncoded().stream()
                                .filter(s -> s != null && !s.isBlank())
                                .toList();
        if (!remain.isEmpty()) {
            List<String> combined = new ArrayList<>(remain);
            combined.addAll(encoded(playerId));
            yaml.set(playerId + ".items", combined);
            if (!save()) {
                logger.severe(
                        "sign-shop pending-items.yml re-enqueue save failed player="
                                + playerId
                                + " count="
                                + combined.size());
            }
        }
        return outcome == null ? 0 : Math.max(0, outcome.deliveredCount());
    }

    static <T> List<Integer> selectFittableIndices(
            T[] storage,
            List<T> items,
            Predicate<T> isEmpty,
            BiPredicate<T, T> isSimilar,
            ToIntFunction<T> amountFn,
            ToIntFunction<T> maxStackFn) {
        if (storage == null || items == null || items.isEmpty()) {
            return List.of();
        }
        int n = storage.length;
        @SuppressWarnings("unchecked")
        T[] simItems = (T[]) new Object[n];
        int[] simAmounts = new int[n];
        for (int i = 0; i < n; i++) {
            T slot = storage[i];
            if (slot != null && !isEmpty.test(slot)) {
                int amt = amountFn.applyAsInt(slot);
                if (amt > 0) {
                    simItems[i] = slot;
                    simAmounts[i] = amt;
                }
            }
        }
        List<Integer> selected = new ArrayList<>();
        for (int idx = 0; idx < items.size(); idx++) {
            T item = items.get(idx);
            if (item == null || isEmpty.test(item)) {
                continue;
            }
            int need = amountFn.applyAsInt(item);
            if (need <= 0) {
                continue;
            }
            int maxStack = Math.max(1, maxStackFn.applyAsInt(item));
            int rem = need;
            int[] planAdd = new int[n];
            boolean[] fillEmpty = new boolean[n];
            for (int s = 0; s < n && rem > 0; s++) {
                if (simItems[s] != null
                        && isSimilar.test(simItems[s], item)
                        && simAmounts[s] < maxStack) {
                    int take = Math.min(rem, maxStack - simAmounts[s]);
                    planAdd[s] = take;
                    rem -= take;
                }
            }
            for (int s = 0; s < n && rem > 0; s++) {
                if (simItems[s] == null) {
                    int take = Math.min(rem, maxStack);
                    planAdd[s] = take;
                    fillEmpty[s] = true;
                    rem -= take;
                }
            }
            if (rem == 0) {
                for (int s = 0; s < n; s++) {
                    if (planAdd[s] > 0) {
                        if (fillEmpty[s]) {
                            simItems[s] = item;
                        }
                        simAmounts[s] += planAdd[s];
                    }
                }
                selected.add(idx);
            }
        }
        return selected;
    }

    private List<String> encoded(UUID playerId) {
        List<String> out = new ArrayList<>();
        if (playerId == null) {
            return out;
        }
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
        try {
            ShopYamlFile.write(file, backupFile, yaml);
            return true;
        } catch (IOException ex) {
            logger.log(Level.SEVERE, "sign-shop pending-items.yml save failed", ex);
            return false;
        }
    }
}
