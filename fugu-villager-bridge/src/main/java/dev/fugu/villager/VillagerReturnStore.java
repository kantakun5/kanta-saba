package dev.fugu.villager;

import java.io.File;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Crash-atomic durable return box for failed villager trades/deliveries/sales with per-item
 * delivery tokens, Player PDC receipts, and synchronous {@code player.saveData()} flushing (BUG-091).
 */
final class VillagerReturnStore implements Listener {
    static final NamespacedKey DELIVERED_TOKENS_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_villager:delivered_tokens"));
    static final int MAX_PDC_TOKENS = 256;

    private record PendingEntry(String token, String encoded, ItemStack stack) {}

    private final File file;
    private final YamlConfiguration yaml;
    private final Logger logger;
    private final Function<ItemStack, String> encoder;
    private final Function<String, ItemStack> decoder;
    private final BooleanSupplier saveHook;
    private final Map<UUID, List<ItemStack>> unpersistedFallback = new ConcurrentHashMap<>();

    VillagerReturnStore(File dataFolder, Logger logger) {
        this(
                dataFolder,
                logger,
                stack -> Base64.getEncoder().encodeToString(stack.clone().serializeAsBytes()),
                row -> ItemStack.deserializeBytes(Base64.getDecoder().decode(row)),
                null);
    }

    VillagerReturnStore(
            File dataFolder,
            Logger logger,
            Function<ItemStack, String> encoder,
            Function<String, ItemStack> decoder) {
        this(dataFolder, logger, encoder, decoder, null);
    }

    VillagerReturnStore(
            File dataFolder,
            Logger logger,
            Function<ItemStack, String> encoder,
            Function<String, ItemStack> decoder,
            BooleanSupplier saveHook) {
        this.file = new File(dataFolder, "villager-returns.yml");
        this.logger = logger;
        this.encoder = encoder;
        this.decoder = decoder;
        this.saveHook = saveHook;
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    synchronized boolean enqueueAll(UUID playerId, List<ItemStack> stacks) {
        if (playerId == null) {
            return false;
        }
        if (stacks == null || stacks.isEmpty()) {
            return true;
        }
        List<PendingEntry> candidates = new ArrayList<>();
        for (ItemStack stack : stacks) {
            if (isEmpty(stack)) {
                continue;
            }
            String encoded = encodeSafely(playerId, stack);
            if (encoded == null) {
                return false;
            }
            candidates.add(new PendingEntry(UUID.randomUUID().toString(), encoded, stack.clone()));
        }
        if (candidates.isEmpty()) {
            return true;
        }
        List<Map<?, ?>> prevEntries = new ArrayList<>(yaml.getMapList(playerId + ".entries"));
        List<?> rawItems = yaml.getList(playerId + ".items");
        List<?> prevItems = rawItems == null ? null : new ArrayList<>(rawItems);
        List<PendingEntry> updated = new ArrayList<>(readEntries(playerId));
        updated.addAll(candidates);
        writeEntries(playerId.toString(), updated);
        yaml.set(playerId + ".items", null);
        if (!save()) {
            restoreRawSection(playerId, prevEntries, prevItems);
            return false;
        }
        return true;
    }

    /**
     * Returns stacks to {@code player}: if online, adds to inventory and stores any leftover
     * durably; if offline, stores all stacks durably. Returns {@code true} only if all items were
     * delivered or durably persisted.
     */
    boolean returnOrStore(Player player, List<ItemStack> stacks) {
        if (player == null) {
            return false;
        }
        if (stacks == null || stacks.isEmpty()) {
            return true;
        }
        if (!player.isOnline()) {
            boolean ok = enqueueAll(player.getUniqueId(), stacks);
            if (!ok) {
                bufferFallback(player.getUniqueId(), stacks);
                logger.severe("villager-returns offline enqueue failed player=" + player.getUniqueId());
            }
            return ok;
        }
        List<ItemStack> overflow = new ArrayList<>();
        for (ItemStack stack : stacks) {
            if (isEmpty(stack)) {
                continue;
            }
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack.clone());
            overflow.addAll(leftover.values());
        }
        if (overflow.isEmpty()) {
            return true;
        }
        boolean ok = enqueueAll(player.getUniqueId(), overflow);
        if (ok) {
            player.sendMessage("インベントリが満杯のため返却アイテムを返却箱に保管しました（空きを作って再ログインすると自動で受け取れます）");
        } else {
            bufferFallback(player.getUniqueId(), overflow);
            logger.severe("villager-returns overflow enqueue failed player=" + player.getUniqueId());
            player.sendMessage("返却アイテムの保管に失敗しました。管理者に連絡してください");
        }
        return ok;
    }

    synchronized int pendingCount(UUID playerId) {
        return playerId == null ? 0 : readEntries(playerId).size();
    }

    int fallbackCount(UUID playerId) {
        List<ItemStack> list = unpersistedFallback.get(playerId);
        return list == null ? 0 : list.size();
    }

    synchronized int deliver(Player player) {
        if (player == null || !player.isOnline()) {
            return 0;
        }
        UUID id = player.getUniqueId();
        List<ItemStack> buffered = unpersistedFallback.remove(id);
        if (buffered != null && !buffered.isEmpty()) {
            if (!enqueueAll(id, buffered)) {
                bufferFallback(id, buffered);
            }
        }
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        if (pdc == null) {
            logger.warning("villager-returns deliver skipped: player PDC unavailable uuid=" + id);
            return 0;
        }
        List<PendingEntry> working = new ArrayList<>(readEntries(id));
        if (working.isEmpty()) {
            return 0;
        }
        int delivered = 0;
        List<PendingEntry> snapshot = List.copyOf(working);
        for (PendingEntry entry : snapshot) {
            int workingIndex = findByToken(working, entry.token());
            if (workingIndex < 0) {
                continue;
            }
            if (entry.stack() == null) {
                continue;
            }
            if (isEmpty(entry.stack())) {
                List<PendingEntry> next = removeAt(working, workingIndex);
                if (!replaceEntriesAndSave(id, next)) {
                    break;
                }
                working = next;
                continue;
            }
            int origAmount = entry.stack().getAmount();
            int priorDelivered = getDeliveredAmount(pdc, entry.token());
            if (priorDelivered >= origAmount) {
                if (!savePlayerData(player)) {
                    break;
                }
                List<PendingEntry> next = removeAt(working, workingIndex);
                if (!replaceEntriesAndSave(id, next)) {
                    break;
                }
                working = next;
                continue;
            }
            PendingEntry active = entry;
            if (priorDelivered > 0) {
                int remAmount = origAmount - priorDelivered;
                ItemStack remStack = entry.stack().clone();
                remStack.setAmount(remAmount);
                String remEncoded = encodeSafely(id, remStack);
                if (remEncoded == null || !savePlayerData(player)) {
                    break;
                }
                PendingEntry split = new PendingEntry(UUID.randomUUID().toString(), remEncoded, remStack);
                List<PendingEntry> splitList = replaceAt(working, workingIndex, List.of(split));
                if (!replaceEntriesAndSave(id, splitList)) {
                    break;
                }
                working = splitList;
                active = split;
            }
            ItemStack toAdd = active.stack().clone();
            int activeAmount = toAdd.getAmount();
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(toAdd);
            int leftoverAmount = sumAmounts(leftover);
            int addedAmount = activeAmount - leftoverAmount;
            if (addedAmount <= 0) {
                continue;
            }
            List<PendingEntry> leftoverEntries = null;
            if (leftoverAmount > 0) {
                leftoverEntries = encodeLeftoverEntries(id, leftover);
            }
            recordDeliveredAmount(pdc, active.token(), addedAmount);
            if (!savePlayerData(player)) {
                break;
            }
            delivered++;
            if (leftoverAmount > 0 && leftoverEntries == null) {
                break;
            }
            int activeIdx = findByToken(working, active.token());
            List<PendingEntry> next =
                    leftoverAmount == 0
                            ? removeAt(working, activeIdx)
                            : replaceAt(working, activeIdx, leftoverEntries);
            if (!replaceEntriesAndSave(id, next)) {
                break;
            }
            working = next;
        }
        if (delivered > 0) {
            player.sendMessage("村人取引の返却アイテムを受け取りました（" + delivered + " スタック）");
        }
        if (!working.isEmpty()) {
            player.sendMessage("インベントリが満杯のため残り " + working.size() + " スタックを返却箱に保持しています");
        }
        return delivered;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        deliver(event.getPlayer());
    }

    private void bufferFallback(UUID playerId, List<ItemStack> stacks) {
        List<ItemStack> target =
                unpersistedFallback.computeIfAbsent(
                        playerId, k -> Collections.synchronizedList(new ArrayList<>()));
        for (ItemStack s : stacks) {
            if (!isEmpty(s)) {
                target.add(s.clone());
            }
        }
    }

    private boolean replaceEntriesAndSave(UUID playerId, List<PendingEntry> next) {
        List<Map<?, ?>> prevEntries = new ArrayList<>(yaml.getMapList(playerId + ".entries"));
        List<?> rawItems = yaml.getList(playerId + ".items");
        List<?> prevItems = rawItems == null ? null : new ArrayList<>(rawItems);
        if (next.isEmpty()) {
            yaml.set(playerId.toString(), null);
        } else {
            writeEntries(playerId.toString(), next);
            yaml.set(playerId + ".items", null);
        }
        if (!save()) {
            restoreRawSection(playerId, prevEntries, prevItems);
            return false;
        }
        return true;
    }

    private void restoreRawSection(UUID playerId, List<Map<?, ?>> prevEntries, List<?> prevItems) {
        if (prevEntries.isEmpty() && (prevItems == null || prevItems.isEmpty())) {
            yaml.set(playerId.toString(), null);
        } else {
            yaml.set(playerId + ".entries", prevEntries.isEmpty() ? null : prevEntries);
            yaml.set(playerId + ".items", prevItems);
        }
    }

    private List<PendingEntry> encodeLeftoverEntries(UUID playerId, Map<Integer, ItemStack> leftover) {
        List<PendingEntry> out = new ArrayList<>();
        for (ItemStack left : leftover.values()) {
            if (isEmpty(left)) {
                continue;
            }
            String encoded = encodeSafely(playerId, left);
            if (encoded == null) {
                return null;
            }
            out.add(new PendingEntry(UUID.randomUUID().toString(), encoded, left.clone()));
        }
        return out;
    }

    private String encodeSafely(UUID playerId, ItemStack stack) {
        try {
            String encoded = encoder.apply(stack);
            if (encoded == null || encoded.isBlank()) {
                logger.warning("villager-returns encode returned blank player=" + playerId);
                return null;
            }
            return encoded;
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "villager-returns encode failed player=" + playerId, ex);
            return null;
        }
    }

    private ItemStack decodeSafely(UUID playerId, String encoded) {
        try {
            return decoder.apply(encoded);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "villager-returns decode failed player=" + playerId, ex);
            return null;
        }
    }

    private List<PendingEntry> readEntries(UUID playerId) {
        List<PendingEntry> out = new ArrayList<>();
        List<Map<?, ?>> rawEntries = yaml.getMapList(playerId + ".entries");
        for (Map<?, ?> row : rawEntries) {
            Object rawTok = row.get("token");
            Object rawItem = row.get("item");
            if (!(rawItem instanceof String encoded) || encoded.isBlank()) {
                continue;
            }
            String token =
                    rawTok instanceof String s && !s.isBlank()
                            ? s
                            : "legacy-" + playerId + "-" + out.size() + "-" + Integer.toHexString(encoded.hashCode());
            out.add(new PendingEntry(token, encoded, decodeSafely(playerId, encoded)));
        }
        List<?> legacy = yaml.getList(playerId + ".items");
        if (legacy != null) {
            int idx = 0;
            for (Object o : legacy) {
                if (o instanceof String s && !s.isBlank()) {
                    String token = "legacy-" + playerId + "-" + idx + "-" + Integer.toHexString(s.hashCode());
                    out.add(new PendingEntry(token, s, decodeSafely(playerId, s)));
                    idx++;
                }
            }
        }
        return out;
    }

    private void writeEntries(String root, List<PendingEntry> entries) {
        List<Map<String, Object>> serialized = new ArrayList<>(entries.size());
        for (PendingEntry entry : entries) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("token", entry.token());
            map.put("item", entry.encoded());
            serialized.add(map);
        }
        yaml.set(root + ".entries", serialized);
    }

    private static int findByToken(List<PendingEntry> list, String token) {
        for (int i = 0; i < list.size(); i++) {
            if (token.equals(list.get(i).token())) {
                return i;
            }
        }
        return -1;
    }

    private static List<PendingEntry> removeAt(List<PendingEntry> list, int index) {
        List<PendingEntry> next = new ArrayList<>(list);
        if (index >= 0 && index < next.size()) {
            next.remove(index);
        }
        return next;
    }

    private static List<PendingEntry> replaceAt(
            List<PendingEntry> list, int index, List<PendingEntry> replacements) {
        List<PendingEntry> next = new ArrayList<>(list.size() + replacements.size());
        for (int i = 0; i < list.size(); i++) {
            if (i == index) {
                next.addAll(replacements);
            } else {
                next.add(list.get(i));
            }
        }
        return next;
    }

    private static int sumAmounts(Map<Integer, ItemStack> leftover) {
        if (leftover == null || leftover.isEmpty()) {
            return 0;
        }
        int sum = 0;
        for (ItemStack stack : leftover.values()) {
            if (!isEmpty(stack)) {
                sum += stack.getAmount();
            }
        }
        return sum;
    }

    private boolean savePlayerData(Player player) {
        try {
            player.saveData();
            return true;
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "villager-returns player.saveData failed uuid=" + player.getUniqueId(), ex);
            return false;
        }
    }

    static int getDeliveredAmount(PersistentDataContainer pdc, String token) {
        if (pdc == null || token == null || token.isBlank()) {
            return 0;
        }
        String raw = pdc.get(DELIVERED_TOKENS_KEY, PersistentDataType.STRING);
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        for (String line : raw.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (token.equals(trimmed)) {
                return Integer.MAX_VALUE;
            }
            int eq = trimmed.lastIndexOf('=');
            if (eq > 0 && token.equals(trimmed.substring(0, eq))) {
                try {
                    return Math.max(0, Integer.parseInt(trimmed.substring(eq + 1)));
                } catch (NumberFormatException ignored) {
                    return 0;
                }
            }
        }
        return 0;
    }

    static void recordDeliveredAmount(PersistentDataContainer pdc, String token, int amount) {
        if (pdc == null || token == null || token.isBlank() || amount <= 0) {
            return;
        }
        LinkedHashMap<String, Integer> entries = new LinkedHashMap<>();
        String raw = pdc.get(DELIVERED_TOKENS_KEY, PersistentDataType.STRING);
        if (raw != null && !raw.isBlank()) {
            for (String line : raw.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                int eq = trimmed.lastIndexOf('=');
                if (eq > 0) {
                    try {
                        entries.put(trimmed.substring(0, eq), Math.max(1, Integer.parseInt(trimmed.substring(eq + 1))));
                    } catch (NumberFormatException ignored) {
                        // skip malformed
                    }
                } else {
                    entries.put(trimmed, Integer.MAX_VALUE);
                }
            }
        }
        entries.remove(token);
        entries.put(token, amount);
        while (entries.size() > MAX_PDC_TOKENS) {
            String eldest = entries.keySet().iterator().next();
            entries.remove(eldest);
        }
        List<String> lines = new ArrayList<>(entries.size());
        for (Map.Entry<String, Integer> entry : entries.entrySet()) {
            lines.add(entry.getKey() + "=" + entry.getValue());
        }
        pdc.set(DELIVERED_TOKENS_KEY, PersistentDataType.STRING, String.join("\n", lines));
    }

    private static boolean isEmpty(ItemStack stack) {
        return stack == null || stack.getAmount() <= 0 || (stack.getType() != null && stack.getType().isAir());
    }

    private boolean save() {
        if (saveHook != null && !saveHook.getAsBoolean()) {
            return false;
        }
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            File tmp = new File(parent, file.getName() + ".tmp");
            yaml.save(tmp);
            try {
                Files.move(
                        tmp.toPath(),
                        file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (Exception ex) {
            logger.log(Level.WARNING, "villager-returns.yml save failed", ex);
            return false;
        }
    }
}
