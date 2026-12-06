package dev.fugu.mob.koma;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Persistent store under {@code plugins/FuguMobBridge/koma-pending.yml} using Paper 26.2
 * {@link ItemStack#serializeAsBytes()} Base64 encoding, corrupt-file backup, atomic temp-file
 * replacement, tick-batched saves, and non-item (skill/coin/proof/ticket) retry queues.
 */
public final class KomaPendingStore {
    private static final int MAX_IDEMPOTENCY_HISTORY = 2000;

    interface NonItemDispatcher {
        boolean grantSkill(Player player, int tier, boolean fromBoss, String idempotencyKey);

        boolean grantProofs(UUID playerId, int proofs);

        boolean deliverTicket(Player player, String rarity, int count);

        CompletableFuture<Boolean> grantCoinsAsync(
                UUID playerId, int coins, String idempotencyKey, String reason);
    }

    interface ItemBytesCodec {
        ItemStack deserialize(byte[] bytes);

        byte[] serialize(ItemStack stack);
    }

    private static final ItemBytesCodec PAPER_CODEC =
            new ItemBytesCodec() {
                @Override
                public ItemStack deserialize(byte[] bytes) {
                    return ItemStack.deserializeBytes(bytes);
                }

                @Override
                public byte[] serialize(ItemStack stack) {
                    return stack.clone().serializeAsBytes();
                }
            };

    private static final NonItemDispatcher SOFT_DEPS_DISPATCHER =
            new NonItemDispatcher() {
                @Override
                public boolean grantSkill(
                        Player player, int tier, boolean fromBoss, String idempotencyKey) {
                    return KomaSoftDeps.openCombatSkillRoll(
                            player, tier, fromBoss, idempotencyKey);
                }

                @Override
                public boolean grantProofs(UUID playerId, int proofs) {
                    return KomaSoftDeps.grantProofs(playerId, proofs);
                }

                @Override
                public boolean deliverTicket(Player player, String rarity, int count) {
                    return KomaSoftDeps.deliverGachaTicket(player, rarity, count);
                }

                @Override
                public CompletableFuture<Boolean> grantCoinsAsync(
                        UUID playerId, int coins, String idempotencyKey, String reason) {
                    return KomaSoftDeps.grantCoinsAsync(playerId, coins, idempotencyKey, reason);
                }
            };

    private final JavaPlugin plugin;
    private final File file;
    private final Logger logger;
    private final YamlConfiguration yaml;
    private boolean dirty;
    private BukkitTask flushTask;

    public KomaPendingStore(File dataFolder, Logger logger) {
        this(null, dataFolder, logger);
    }

    public KomaPendingStore(JavaPlugin plugin, File dataFolder, Logger logger) {
        this.plugin = plugin;
        Objects.requireNonNull(dataFolder, "dataFolder");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.file = new File(dataFolder, "koma-pending.yml");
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
            logger.log(
                    Level.WARNING,
                    "koma-pending.yml unreadable; backing up corrupt file before reinitializing",
                    ex);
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
            logger.log(Level.WARNING, "koma-pending.yml corrupt backup failed", ex);
        }
    }

    public synchronized boolean isEncounterSettled(String encounterId) {
        if (encounterId == null || encounterId.isBlank()) {
            return false;
        }
        return yaml.getStringList("settled-encounters").contains(encounterId);
    }

    /** Marks {@code encounterId} settled; returns {@code true} if newly recorded, {@code false} if replay. */
    public synchronized boolean markEncounterSettled(String encounterId) {
        if (encounterId == null || encounterId.isBlank()) {
            return false;
        }
        Set<String> settled = new LinkedHashSet<>(yaml.getStringList("settled-encounters"));
        if (!settled.add(encounterId)) {
            return false;
        }
        trimOldest(settled, MAX_IDEMPOTENCY_HISTORY);
        yaml.set("settled-encounters", new ArrayList<>(settled));
        markDirty();
        return true;
    }

    /** Marks a fine-grained reward key delivered; returns {@code true} if newly recorded. */
    public synchronized boolean markRewardDelivered(String rewardKey) {
        if (rewardKey == null || rewardKey.isBlank()) {
            return false;
        }
        Set<String> keys = new LinkedHashSet<>(yaml.getStringList("delivered-rewards"));
        if (!keys.add(rewardKey)) {
            return false;
        }
        trimOldest(keys, MAX_IDEMPOTENCY_HISTORY);
        yaml.set("delivered-rewards", new ArrayList<>(keys));
        markDirty();
        return true;
    }

    public synchronized boolean isRewardDelivered(String rewardKey) {
        if (rewardKey == null || rewardKey.isBlank()) {
            return false;
        }
        return yaml.getStringList("delivered-rewards").contains(rewardKey);
    }

    public synchronized void enqueue(
            UUID playerId, String encounterId, String label, ItemStack stack) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(stack, "stack");
        if (stack.getType().isAir() || stack.getAmount() <= 0) {
            return;
        }
        String encoded = Base64.getEncoder().encodeToString(stack.clone().serializeAsBytes());
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("encounterId", encounterId == null ? "" : encounterId);
        entry.put("label", label == null ? "お宝" : label);
        entry.put("itemBytes", encoded);
        enqueueEntryMap("pending." + playerId + ".items", entry);
    }

    synchronized void enqueueItemBytes(
            UUID playerId, String encounterId, String label, byte[] rawBytes) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(rawBytes, "rawBytes");
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("encounterId", encounterId == null ? "" : encounterId);
        entry.put("label", label == null ? "お宝" : label);
        entry.put("itemBytes", Base64.getEncoder().encodeToString(rawBytes));
        enqueueEntryMap("pending." + playerId + ".items", entry);
    }

    synchronized void enqueueCorruptItemBase64ForTest(
            UUID playerId, String encounterId, String label, String invalidBase64) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("encounterId", encounterId == null ? "" : encounterId);
        entry.put("label", label == null ? "お宝" : label);
        entry.put("itemBytes", invalidBase64);
        enqueueEntryMap("pending." + playerId + ".items", entry);
    }

    public synchronized void enqueueSkill(
            UUID playerId, int tier, boolean fromBoss, String idempotencyKey) {
        if (playerId == null || tier <= 0 || idempotencyKey == null || idempotencyKey.isBlank()) {
            return;
        }
        String path = "pending." + playerId + ".skills";
        if (containsIdempotencyKey(path, idempotencyKey)) {
            return;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("idempotencyKey", idempotencyKey);
        entry.put("tier", tier);
        entry.put("fromBoss", fromBoss);
        enqueueEntryMap(path, entry);
    }

    public synchronized void enqueueCoins(
            UUID playerId, int coins, String idempotencyKey, String reason) {
        if (playerId == null || coins <= 0 || idempotencyKey == null || idempotencyKey.isBlank()) {
            return;
        }
        String path = "pending." + playerId + ".coins";
        if (containsIdempotencyKey(path, idempotencyKey)) {
            return;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("idempotencyKey", idempotencyKey);
        entry.put("coins", coins);
        entry.put("reason", reason == null || reason.isBlank() ? "koma_reward" : reason);
        enqueueEntryMap(path, entry);
    }

    public synchronized void enqueueProofs(
            UUID playerId, int proofs, String idempotencyKey) {
        if (playerId == null || proofs <= 0 || idempotencyKey == null || idempotencyKey.isBlank()) {
            return;
        }
        String path = "pending." + playerId + ".proofs";
        if (containsIdempotencyKey(path, idempotencyKey)) {
            return;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("idempotencyKey", idempotencyKey);
        entry.put("proofs", proofs);
        enqueueEntryMap(path, entry);
    }

    public synchronized void enqueueTicket(
            UUID playerId, String rarity, int count, String idempotencyKey) {
        if (playerId == null
                || rarity == null
                || rarity.isBlank()
                || count <= 0
                || idempotencyKey == null
                || idempotencyKey.isBlank()) {
            return;
        }
        String path = "pending." + playerId + ".tickets";
        if (containsIdempotencyKey(path, idempotencyKey)) {
            return;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("idempotencyKey", idempotencyKey);
        entry.put("rarity", rarity);
        entry.put("count", count);
        enqueueEntryMap(path, entry);
    }

    private boolean containsIdempotencyKey(String path, String idempotencyKey) {
        for (Map<?, ?> row : readEntryList(path)) {
            if (idempotencyKey.equals(String.valueOf(row.get("idempotencyKey")))) {
                return true;
            }
        }
        return false;
    }

    /** Package-private raw enqueue for Bukkit-free unit testing of persistence & atomic saves. */
    synchronized void enqueueRaw(
            UUID playerId, String encounterId, String label, Map<String, Object> rawItem) {
        Objects.requireNonNull(playerId, "playerId");
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("encounterId", encounterId == null ? "" : encounterId);
        entry.put("label", label == null ? "お宝" : label);
        entry.put("raw", rawItem == null ? Map.of() : new LinkedHashMap<>(rawItem));
        enqueueEntryMap("pending." + playerId + ".items", entry);
    }

    private void enqueueEntryMap(String path, Map<String, Object> entry) {
        List<Map<?, ?>> list = new ArrayList<>(readEntryList(path));
        list.add(entry);
        yaml.set(path, list);
        markDirty();
    }

    public synchronized int pendingCount(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        return readEntryList("pending." + playerId + ".items").size()
                + readEntryList("pending." + playerId + ".skills").size()
                + readEntryList("pending." + playerId + ".coins").size()
                + readEntryList("pending." + playerId + ".proofs").size()
                + readEntryList("pending." + playerId + ".tickets").size();
    }

    synchronized int pendingItemCount(UUID playerId) {
        return playerId == null ? 0 : readEntryList("pending." + playerId + ".items").size();
    }

    synchronized List<Map<?, ?>> rawEntries(UUID playerId) {
        if (playerId == null) {
            return List.of();
        }
        return List.copyOf(readEntryList("pending." + playerId + ".items"));
    }

    /** Delivers all fitting pending items and retries non-item rewards; skips dead/offline players. */
    public synchronized int deliver(Player player) {
        if (player == null || !player.isOnline() || player.isDead()) {
            return 0;
        }
        int delivered = deliverItemsInternal(player, PAPER_CODEC);
        delivered += deliverNonItemsInternal(player.getUniqueId(), player, SOFT_DEPS_DISPATCHER);
        cleanupPlayerNodeIfEmpty(player.getUniqueId());
        flushNow();
        return delivered;
    }

    synchronized int deliverItemsWithCodecForTest(
            UUID playerId, ItemBytesCodec codec, java.util.function.Predicate<ItemStack> receiver) {
        String path = "pending." + playerId + ".items";
        List<Map<?, ?>> entries = readEntryList(path);
        if (entries.isEmpty()) {
            return 0;
        }
        int delivered = 0;
        List<Map<?, ?>> remain = new ArrayList<>();
        for (Map<?, ?> entry : entries) {
            ItemStack stack;
            try {
                stack = decodeItemEntry(entry, codec);
            } catch (RuntimeException ex) {
                logger.log(
                        Level.WARNING,
                        "koma pending item decode failed player=" + playerId + " (preserving entry)",
                        ex);
                remain.add(entry);
                continue;
            }
            if (stack == null) {
                logger.warning(
                        "koma pending item missing payload player=" + playerId + " (preserving entry)");
                remain.add(entry);
                continue;
            }
            if (receiver.test(stack)) {
                delivered++;
            } else {
                remain.add(entry);
            }
        }
        yaml.set(path, remain.isEmpty() ? null : remain);
        cleanupPlayerNodeIfEmpty(playerId);
        flushNow();
        return delivered;
    }

    synchronized int deliverNonItemsForTest(UUID playerId, NonItemDispatcher dispatcher) {
        int count = deliverNonItemsInternal(playerId, null, dispatcher);
        cleanupPlayerNodeIfEmpty(playerId);
        flushNow();
        return count;
    }

    private int deliverItemsInternal(Player player, ItemBytesCodec codec) {
        UUID playerId = player.getUniqueId();
        String path = "pending." + playerId + ".items";
        List<Map<?, ?>> entries = readEntryList(path);
        if (entries.isEmpty()) {
            return 0;
        }
        int delivered = 0;
        List<Map<?, ?>> remain = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            Map<?, ?> entry = entries.get(i);
            ItemStack stack;
            try {
                stack = decodeItemEntry(entry, codec);
            } catch (RuntimeException ex) {
                logger.log(
                        Level.WARNING,
                        "koma pending item decode failed player=" + playerId + " (preserving entry)",
                        ex);
                remain.add(entry);
                continue;
            }
            if (stack == null) {
                logger.warning(
                        "koma pending item missing/unknown payload player="
                                + playerId
                                + " (preserving entry)");
                remain.add(entry);
                continue;
            }
            if (stack.getType().isAir() || stack.getAmount() <= 0) {
                continue;
            }
            if (!KomaInventoryFit.canFit(player.getInventory(), stack)) {
                remain.add(entry);
                continue;
            }
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack.clone());
            if (leftover.isEmpty()) {
                delivered++;
            } else {
                for (ItemStack rest : leftover.values()) {
                    if (rest != null && !rest.getType().isAir() && rest.getAmount() > 0) {
                        Map<String, Object> copy = new LinkedHashMap<>();
                        copy.put("encounterId", entry.get("encounterId"));
                        copy.put("label", entry.get("label"));
                        copy.put(
                                "itemBytes",
                                Base64.getEncoder().encodeToString(codec.serialize(rest)));
                        remain.add(copy);
                    }
                }
            }
        }
        yaml.set(path, remain.isEmpty() ? null : remain);
        return delivered;
    }

    private static ItemStack decodeItemEntry(Map<?, ?> entry, ItemBytesCodec codec) {
        Object rawBytes = entry.get("itemBytes");
        if (rawBytes instanceof String b64 && !b64.isBlank()) {
            byte[] decoded = Base64.getDecoder().decode(b64);
            return codec.deserialize(decoded);
        }
        Object legacyItem = entry.get("item");
        if (legacyItem instanceof ItemStack stack) {
            return stack;
        }
        return null;
    }

    private int deliverNonItemsInternal(
            UUID playerId, Player onlinePlayer, NonItemDispatcher dispatcher) {
        int delivered = 0;

        // 1. Pending skill rolls
        String skillPath = "pending." + playerId + ".skills";
        List<Map<?, ?>> skills = readEntryList(skillPath);
        if (!skills.isEmpty()) {
            List<Map<?, ?>> remainSkills = new ArrayList<>();
            for (Map<?, ?> row : skills) {
                int tier = asInt(row.get("tier"), 0);
                boolean fromBoss = Boolean.TRUE.equals(row.get("fromBoss"));
                String key = asString(row.get("idempotencyKey"));
                if (tier <= 0 || key.isBlank()) {
                    continue;
                }
                if (dispatcher.grantSkill(onlinePlayer, tier, fromBoss, key)) {
                    delivered++;
                } else {
                    remainSkills.add(row);
                }
            }
            yaml.set(skillPath, remainSkills.isEmpty() ? null : remainSkills);
        }

        // 2. Pending hunter proofs
        String proofPath = "pending." + playerId + ".proofs";
        List<Map<?, ?>> proofsList = readEntryList(proofPath);
        if (!proofsList.isEmpty()) {
            List<Map<?, ?>> remainProofs = new ArrayList<>();
            for (Map<?, ?> row : proofsList) {
                int proofs = asInt(row.get("proofs"), 0);
                if (proofs <= 0) {
                    continue;
                }
                if (dispatcher.grantProofs(playerId, proofs)) {
                    delivered++;
                } else {
                    remainProofs.add(row);
                }
            }
            yaml.set(proofPath, remainProofs.isEmpty() ? null : remainProofs);
        }

        // 3. Pending gacha tickets
        String ticketPath = "pending." + playerId + ".tickets";
        List<Map<?, ?>> tickets = readEntryList(ticketPath);
        if (!tickets.isEmpty()) {
            List<Map<?, ?>> remainTickets = new ArrayList<>();
            for (Map<?, ?> row : tickets) {
                String rarity = asString(row.get("rarity"));
                int count = asInt(row.get("count"), 0);
                if (rarity.isBlank() || count <= 0) {
                    continue;
                }
                if (dispatcher.deliverTicket(onlinePlayer, rarity, count)) {
                    delivered++;
                } else {
                    remainTickets.add(row);
                }
            }
            yaml.set(ticketPath, remainTickets.isEmpty() ? null : remainTickets);
        }

        // 4. Pending coins
        String coinPath = "pending." + playerId + ".coins";
        List<Map<?, ?>> coinsList = readEntryList(coinPath);
        if (!coinsList.isEmpty()) {
            List<Map<?, ?>> remainCoins = new ArrayList<>();
            for (Map<?, ?> row : coinsList) {
                int coins = asInt(row.get("coins"), 0);
                String key = asString(row.get("idempotencyKey"));
                String reason = asString(row.get("reason"));
                if (coins <= 0 || key.isBlank()) {
                    continue;
                }
                CompletableFuture<Boolean> future =
                        dispatcher.grantCoinsAsync(playerId, coins, key, reason);
                if (future == null) {
                    remainCoins.add(row);
                } else if (future.isDone()) {
                    if (!future.isCompletedExceptionally()
                            && Boolean.TRUE.equals(future.getNow(false))) {
                        delivered++;
                    } else {
                        remainCoins.add(row);
                    }
                } else {
                    delivered++;
                    future.whenComplete(
                            (ok, err) -> {
                                if (!Boolean.TRUE.equals(ok)) {
                                    enqueueCoins(playerId, coins, key, reason);
                                }
                            });
                }
            }
            yaml.set(coinPath, remainCoins.isEmpty() ? null : remainCoins);
        }

        return delivered;
    }

    private void cleanupPlayerNodeIfEmpty(UUID playerId) {
        if (pendingCount(playerId) == 0) {
            yaml.set("pending." + playerId, null);
        }
    }

    /** Marks store dirty and schedules a single batched flush on the next tick when plugin is active. */
    public synchronized void markDirty() {
        dirty = true;
        if (plugin != null && plugin.isEnabled() && Bukkit.getServer() != null) {
            if (flushTask == null) {
                try {
                    flushTask =
                            Bukkit.getScheduler()
                                    .runTask(plugin, this::flushIfDirty);
                } catch (RuntimeException ex) {
                    flushTask = null;
                    save();
                }
            }
        } else {
            save();
        }
    }

    private synchronized void flushIfDirty() {
        flushTask = null;
        if (dirty) {
            save();
        }
    }

    public synchronized boolean flushNow() {
        if (flushTask != null) {
            flushTask.cancel();
            flushTask = null;
        }
        return save();
    }

    public synchronized boolean save() {
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                Files.createDirectories(parent.toPath());
            }
            Path target = file.toPath();
            Path tmp = target.resolveSibling(file.getName() + ".tmp");
            Files.writeString(tmp, yaml.saveToString(), StandardCharsets.UTF_8);
            try {
                Files.move(
                        tmp,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
            return true;
        } catch (IOException ex) {
            logger.log(Level.WARNING, "koma-pending.yml save failed", ex);
            return false;
        }
    }

    private List<Map<?, ?>> readEntryList(String path) {
        List<?> raw = yaml.getList(path);
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<Map<?, ?>> out = new ArrayList<>();
        for (Object o : raw) {
            if (o instanceof Map<?, ?> map) {
                out.add(map);
            }
        }
        return out;
    }

    private static int asInt(Object val, int fallback) {
        return val instanceof Number n ? n.intValue() : fallback;
    }

    private static String asString(Object val) {
        return val == null ? "" : String.valueOf(val);
    }

    private static void trimOldest(Set<String> set, int maxSize) {
        while (set.size() > maxSize) {
            var it = set.iterator();
            if (!it.hasNext()) {
                break;
            }
            it.next();
            it.remove();
        }
    }
}
