package dev.fugu.trade;

import java.io.File;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Durable leftover items when inventory is full or after capture migration. Auto-delivered on join
 * / reopen / respawn. Persists removals atomically BEFORE granting items to prevent crash dupes.
 */
final class TradePendingStore {
    record DeliverOutcome(int deliveredCount, List<String> remainingEncoded) {}

    private final File file;
    private final YamlConfiguration yaml;
    private final Logger logger;

    TradePendingStore(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "pending-items.yml");
        this.logger = logger;
        this.yaml = TradeYamlFile.loadOrPreserveCorrupt(file, logger);
    }

    synchronized boolean enqueue(UUID playerId, ItemStack stack) {
        if (playerId == null || TradeSession.isEmpty(stack)) {
            return true;
        }
        return enqueueAll(playerId, List.of(stack));
    }

    synchronized boolean enqueueAll(UUID playerId, List<ItemStack> stacks) {
        if (playerId == null || stacks == null || stacks.isEmpty()) {
            return true;
        }
        Map<UUID, List<ItemStack>> batch = new LinkedHashMap<>();
        batch.put(playerId, stacks);
        return enqueueBatch(batch);
    }

    synchronized boolean enqueueBoth(
            UUID leftId, List<ItemStack> leftStacks, UUID rightId, List<ItemStack> rightStacks) {
        Map<UUID, List<ItemStack>> batch = new LinkedHashMap<>();
        if (leftId != null && leftStacks != null && !leftStacks.isEmpty()) {
            batch.put(leftId, leftStacks);
        }
        if (rightId != null && rightStacks != null && !rightStacks.isEmpty()) {
            batch.put(rightId, rightStacks);
        }
        if (batch.isEmpty()) {
            return true;
        }
        return enqueueBatch(batch);
    }

    synchronized boolean enqueueBatch(Map<UUID, List<ItemStack>> perPlayer) {
        if (perPlayer == null || perPlayer.isEmpty()) {
            return true;
        }
        Map<UUID, List<String>> encodedBatch = new LinkedHashMap<>();
        for (Map.Entry<UUID, List<ItemStack>> entry : perPlayer.entrySet()) {
            UUID id = entry.getKey();
            if (id == null || entry.getValue() == null || entry.getValue().isEmpty()) {
                continue;
            }
            List<String> encoded = new ArrayList<>();
            for (ItemStack stack : entry.getValue()) {
                if (!TradeSession.isEmpty(stack)) {
                    encoded.add(Base64.getEncoder().encodeToString(stack.clone().serializeAsBytes()));
                }
            }
            if (!encoded.isEmpty()) {
                encodedBatch.put(id, encoded);
            }
        }
        return enqueueRawBatch(encodedBatch);
    }

    synchronized boolean enqueueRawBatch(Map<UUID, List<String>> perPlayerEncoded) {
        if (perPlayerEncoded == null || perPlayerEncoded.isEmpty()) {
            return true;
        }
        Map<UUID, List<String>> previous = new LinkedHashMap<>();
        boolean anyAdded = false;
        for (Map.Entry<UUID, List<String>> entry : perPlayerEncoded.entrySet()) {
            UUID id = entry.getKey();
            List<String> additions = entry.getValue();
            if (id == null || additions == null || additions.isEmpty()) {
                continue;
            }
            List<String> prev = encoded(id);
            previous.put(id, new ArrayList<>(prev));
            List<String> next = new ArrayList<>(prev);
            for (String s : additions) {
                if (s != null && !s.isBlank()) {
                    next.add(s);
                    anyAdded = true;
                }
            }
            yaml.set(id + ".items", next);
        }
        if (!anyAdded) {
            return true;
        }
        if (!save()) {
            for (Map.Entry<UUID, List<String>> prev : previous.entrySet()) {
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
        return encoded(playerId).size();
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
                        String enc = rawItems.get(i);
                        ItemStack stack;
                        try {
                            stack = ItemStack.deserializeBytes(Base64.getDecoder().decode(enc));
                        } catch (RuntimeException ex) {
                            logger.log(Level.WARNING, "pending item decode failed for " + id, ex);
                            remain.add(enc);
                            continue;
                        }
                        if (TradeSession.isEmpty(stack)) {
                            continue;
                        }
                        try {
                            var leftover = player.getInventory().addItem(stack);
                            if (leftover.isEmpty()) {
                                delivered++;
                            } else {
                                for (ItemStack left : leftover.values()) {
                                    if (!TradeSession.isEmpty(left)) {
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
            String enc = rawItems.get(i);
            ItemStack stack;
            try {
                stack = ItemStack.deserializeBytes(Base64.getDecoder().decode(enc));
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "pending item decode failed during fit check player=" + playerId, ex);
                continue;
            }
            if (TradeSession.isEmpty(stack)) {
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
                TradeLogic.selectFittableIndices(
                        storage,
                        candidates,
                        TradeSession::isEmpty,
                        (a, b) -> a != null && b != null && a.isSimilar(b),
                        ItemStack::getAmount,
                        s -> Math.max(1, s.getMaxStackSize()));
        List<Integer> out = new ArrayList<>(fitIdx.size());
        for (int idx : fitIdx) {
            out.add(candidateRawIdx.get(idx));
        }
        return out;
    }

    /**
     * Removes queued items and persists atomically BEFORE invoking {@code deliverFn}. If persisting
     * fails, the queue is restored untouched and {@code deliverFn} is not called.
     */
    synchronized int deliverRaw(UUID playerId, Function<List<String>, DeliverOutcome> deliverFn) {
        return deliverSelectedRaw(playerId, null, deliverFn);
    }

    /**
     * Selects only the items guaranteed to fit via {@code selectorFn} (when non-null), atomically
     * persists their removal before invoking {@code deliverFn}, and restores un-granted items if
     * {@code deliverFn} throws or returns leftovers.
     */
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
                    "pending delivery threw exception; restoring items for " + playerId,
                    ex);
            List<String> restore = new ArrayList<>(toDeliver);
            restore.addAll(encoded(playerId));
            yaml.set(playerId + ".items", restore);
            if (!save()) {
                logger.severe(
                        "pending-items.yml restore save failed after exception for "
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
                        "pending-items.yml re-enqueue save failed for "
                                + playerId
                                + " count="
                                + combined.size());
            }
        }
        return outcome == null ? 0 : Math.max(0, outcome.deliveredCount());
    }

    synchronized List<String> encodedSnapshot(UUID playerId) {
        return List.copyOf(encoded(playerId));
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
        for (Object o : raw) {
            if (o instanceof String s && !s.isBlank()) {
                out.add(s);
            }
        }
        return out;
    }

    private boolean save() {
        return TradeYamlFile.writeAtomically(file, yaml, logger);
    }
}
