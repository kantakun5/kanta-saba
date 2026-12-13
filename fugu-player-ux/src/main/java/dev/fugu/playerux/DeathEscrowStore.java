package dev.fugu.playerux;

import dev.fugu.api.map.DeathLifecycleSpi;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Durable death escrow store (YAML, atomic snapshot writes + expiry purge). */
public final class DeathEscrowStore {
    private record EscrowRow(
            UUID escrowId,
            UUID playerId,
            String worldName,
            double x,
            double y,
            double z,
            long createdAtMs,
            long expiresAtMs,
            String statusName,
            List<String> itemBytes) {}

    private final JavaPlugin plugin;
    private final File storeFile;
    private final long ttlMs;
    private final Object writeLock = new Object();
    private final AtomicLong saveSeq = new AtomicLong(0L);
    private final long[] lastWrittenSeq = {0L};
    private final ConcurrentHashMap<UUID, DeathEscrow> openByPlayer = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, DeathEscrow> byId = new ConcurrentHashMap<>();

    public DeathEscrowStore(JavaPlugin plugin) {
        this.plugin = plugin;
        this.storeFile = new File(plugin.getDataFolder(), "death-escrow.yml");
        this.ttlMs =
                Math.max(
                        60_000L,
                        plugin.getConfig().getLong("deathkeep-ttl-ms", 48L * 60L * 60L * 1000L));
        load();
    }

    public Optional<DeathEscrow> openFor(UUID playerId) {
        DeathEscrow escrow = openByPlayer.get(playerId);
        if (escrow == null || !escrow.isOpen()) {
            return Optional.empty();
        }
        return Optional.of(escrow);
    }

    public DeathEscrow create(Player player, Location location, List<ItemStack> items) {
        UUID playerId = player.getUniqueId();
        openFor(playerId).ifPresent(this::dropAllAndClose);
        long now = System.currentTimeMillis();
        UUID id = UUID.randomUUID();
        String worldName = location.getWorld() == null ? "world" : location.getWorld().getName();
        DeathEscrow escrow =
                new DeathEscrow(
                        id,
                        playerId,
                        worldName,
                        location.getX(),
                        location.getY(),
                        location.getZ(),
                        now,
                        now + ttlMs,
                        items,
                        DeathEscrow.Status.OPEN);
        byId.put(id, escrow);
        openByPlayer.put(playerId, escrow);
        saveAsync();
        return escrow;
    }

    /** Pay success: selected already given. Drop the rest. Caller must have trySettle()'d. */
    public void closeAfterPaid(DeathEscrow escrow) {
        closeAfterPaid(escrow, escrow.unselectedItems());
    }

    /** Pay success: selected already given. Drop the pre-snapshotted unselected items. */
    public void closeAfterPaid(DeathEscrow escrow, List<ItemStack> unselectedSnapshot) {
        escrow.markClosed();
        BagSoftDep.unlockEscrow(escrow.items());
        List<ItemStack> toDrop =
                unselectedSnapshot == null ? List.of() : List.copyOf(unselectedSnapshot);
        boolean anyToDrop = toDrop.stream().anyMatch(stack -> !DeathKeepPricing.isEmpty(stack));
        if (!anyToDrop) {
            DeathItemSummaryBuilder.notifyResolved(
                    DeathKeepListener.loadDeathLifecycleSpi(),
                    DeathItemSummaryBuilder.resolvedEvent(
                            escrow.escrowId(),
                            escrow.playerId(),
                            true,
                            System.currentTimeMillis()));
        } else {
            dropItems(escrow, toDrop);
        }
        byId.remove(escrow.escrowId());
        openByPlayer.remove(escrow.playerId(), escrow);
        saveAsync();
    }

    /** Close / expire / replaced: drop every unpaid item. */
    public void dropAllAndClose(DeathEscrow escrow) {
        if (!escrow.trySettle()) {
            byId.remove(escrow.escrowId());
            openByPlayer.remove(escrow.playerId(), escrow);
            return;
        }
        escrow.markClosed();
        BagSoftDep.unlockEscrow(escrow.items());
        dropItems(escrow, escrow.allItems());
        byId.remove(escrow.escrowId());
        openByPlayer.remove(escrow.playerId(), escrow);
        saveAsync();
    }

    public void finalizeEscrow(DeathEscrow escrow, boolean ignored) {
        dropAllAndClose(escrow);
    }

    public void dropItems(DeathEscrow escrow, List<ItemStack> stacks) {
        World world = resolveWorld(escrow.worldName());
        if (world == null) {
            plugin.getLogger()
                    .warning("deathkeep drop skipped — unknown world " + escrow.worldName());
            // Nothing materialised: resolve (not recovered) so ESCROW_HELD cannot leak in map.db.
            dropItemsWith(
                    escrow,
                    stacks,
                    null,
                    DeathKeepListener::loadDeathLifecycleSpi,
                    System::currentTimeMillis);
            return;
        }
        Location loc = escrow.toLocation(world);
        PluginTasks.runSync(
                plugin,
                () ->
                        dropItemsWith(
                                escrow,
                                stacks,
                                stack -> world.dropItemNaturally(loc, stack),
                                DeathKeepListener::loadDeathLifecycleSpi,
                                System::currentTimeMillis));
    }

    /**
     * Core drop path used by {@link #dropItems} (and unit tests with a fake dropper).
     *
     * <p>Only stacks whose {@code dropper} returned a non-null {@link Item} count as spawned:
     * ids, stack/item counts and key items are aggregated from those stacks alone. When the
     * dropper is {@code null} (world unavailable) or no stack materialised, the escrow is
     * resolved as not-recovered instead of dropped so the map side cannot retain a stale
     * {@code ESCROW_HELD} row forever.
     */
    static void dropItemsWith(
            DeathEscrow escrow,
            List<ItemStack> stacks,
            Function<ItemStack, Item> dropper,
            Supplier<DeathLifecycleSpi> spiSupplier,
            LongSupplier nowMs) {
        dropItemsWith(
                escrow,
                stacks,
                dropper == null
                        ? null
                        : stack -> {
                            Item dropped = dropper.apply(stack.clone());
                            return dropped == null ? null : dropped.getUniqueId();
                        },
                DeathKeepPricing::isEmpty,
                ItemStack::getAmount,
                DeathItemSummaryBuilder::inputOf,
                spiSupplier,
                nowMs);
    }

    /**
     * Generic core behind {@link #dropItemsWith(DeathEscrow, List, Function, Supplier,
     * LongSupplier)}. Item inspection/extraction is injected so headless unit tests can drive the
     * exact production aggregation/notification logic with pure fake stacks (Paper {@code
     * ItemStack} cannot be constructed without a server, cf. {@code DeathKeepPricingTest}'s
     * {@code AppraisalItem} precedent) while production passes the real Bukkit functions.
     */
    static <T> void dropItemsWith(
            DeathEscrow escrow,
            List<T> stacks,
            Function<T, UUID> dropper,
            Predicate<? super T> emptyFn,
            ToIntFunction<? super T> amountFn,
            Function<? super T, DeathItemSummaryBuilder.ItemInput> inputFn,
            Supplier<DeathLifecycleSpi> spiSupplier,
            LongSupplier nowMs) {
        List<UUID> spawnedItemEntityIds = new ArrayList<>();
        List<T> spawnedStacks = new ArrayList<>();
        if (dropper != null && stacks != null) {
            for (T stack : stacks) {
                if (stack == null || emptyFn.test(stack)) {
                    continue;
                }
                UUID spawnedId = dropper.apply(stack);
                if (spawnedId != null) {
                    spawnedStacks.add(stack);
                    spawnedItemEntityIds.add(spawnedId);
                }
            }
        }
        DeathLifecycleSpi spi = spiSupplier == null ? null : spiSupplier.get();
        if (spawnedStacks.isEmpty()) {
            DeathItemSummaryBuilder.notifyResolved(
                    spi,
                    DeathItemSummaryBuilder.resolvedEvent(
                            escrow.escrowId(), escrow.playerId(), false, nowMs.getAsLong()));
            return;
        }
        List<DeathItemSummaryBuilder.ItemInput> inputs = new ArrayList<>();
        int droppedItems = 0;
        for (T stack : spawnedStacks) {
            droppedItems += amountFn.applyAsInt(stack);
            DeathItemSummaryBuilder.ItemInput input = inputFn.apply(stack);
            if (input != null) {
                inputs.add(input);
            }
        }
        DeathItemSummaryBuilder.notifyDropped(
                spi,
                DeathItemSummaryBuilder.droppedEvent(
                        escrow.escrowId(),
                        escrow.playerId(),
                        escrow.worldName(),
                        escrow.x(),
                        escrow.y(),
                        escrow.z(),
                        spawnedStacks.size(),
                        droppedItems,
                        DeathItemSummaryBuilder.buildKeyItems(inputs),
                        spawnedItemEntityIds,
                        nowMs.getAsLong()));
    }

    public void expireSweep() {
        sweepEntries(byId, openByPlayer, System.currentTimeMillis(), this::dropAllAndClose);
    }

    /**
     * Settles expired OPEN escrows and purges closed/expired remnants from both {@code byId} and
     * {@code openByPlayer} so long-running servers do not leak closed escrow objects.
     */
    static int sweepEntries(
            Map<UUID, DeathEscrow> byId,
            Map<UUID, DeathEscrow> openByPlayer,
            long nowMs,
            Consumer<DeathEscrow> onExpired) {
        List<DeathEscrow> expired = new ArrayList<>();
        for (DeathEscrow escrow : byId.values()) {
            if (escrow.status() == DeathEscrow.Status.OPEN && nowMs >= escrow.expiresAtMs()) {
                expired.add(escrow);
            }
        }
        for (DeathEscrow escrow : expired) {
            if (onExpired != null) {
                onExpired.accept(escrow);
            }
        }
        byId.entrySet().removeIf(entry -> entry.getValue().status() != DeathEscrow.Status.OPEN);
        openByPlayer
                .entrySet()
                .removeIf(entry -> entry.getValue().status() != DeathEscrow.Status.OPEN);
        return expired.size();
    }

    public void saveAsync() {
        long seq = saveSeq.incrementAndGet();
        List<EscrowRow> snapshot = snapshotOpenRows();
        PluginTasks.runAsync(plugin, () -> writeSnapshot(seq, snapshot));
    }

    public void saveSync() {
        long seq = saveSeq.incrementAndGet();
        writeSnapshot(seq, snapshotOpenRows());
    }

    private List<EscrowRow> snapshotOpenRows() {
        List<EscrowRow> rows = new ArrayList<>();
        for (DeathEscrow escrow : byId.values()) {
            if (escrow.status() != DeathEscrow.Status.OPEN) {
                continue;
            }
            rows.add(
                    new EscrowRow(
                            escrow.escrowId(),
                            escrow.playerId(),
                            escrow.worldName(),
                            escrow.x(),
                            escrow.y(),
                            escrow.z(),
                            escrow.createdAtMs(),
                            escrow.expiresAtMs(),
                            escrow.status().name(),
                            encodeItems(escrow.items())));
        }
        return List.copyOf(rows);
    }

    private void writeSnapshot(long seq, List<EscrowRow> rows) {
        YamlConfiguration yaml = new YamlConfiguration();
        for (EscrowRow row : rows) {
            String base = "escrows." + row.escrowId();
            yaml.set(base + ".player", row.playerId().toString());
            yaml.set(base + ".world", row.worldName());
            yaml.set(base + ".x", row.x());
            yaml.set(base + ".y", row.y());
            yaml.set(base + ".z", row.z());
            yaml.set(base + ".created", row.createdAtMs());
            yaml.set(base + ".expires", row.expiresAtMs());
            yaml.set(base + ".status", row.statusName());
            yaml.set(base + ".items-bytes", row.itemBytes());
        }
        try {
            writeTextIfNewer(storeFile.toPath(), seq, lastWrittenSeq, writeLock, yaml.saveToString());
        } catch (IOException | RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to save death escrow", ex);
        }
    }

    static boolean writeTextIfNewer(
            Path target, long seq, long[] lastWrittenSeq, Object writeLock, String content)
            throws IOException {
        synchronized (writeLock) {
            if (seq <= lastWrittenSeq[0]) {
                return false;
            }
            Path parent = target.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            try {
                Files.move(
                        tmp,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            lastWrittenSeq[0] = seq;
            return true;
        }
    }

    private void load() {
        if (!storeFile.exists()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(storeFile);
        ConfigurationSection root = yaml.getConfigurationSection("escrows");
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
                DeathEscrow.Status status =
                        DeathEscrow.Status.valueOf(sec.getString("status", "OPEN"));
                if (status != DeathEscrow.Status.OPEN) {
                    continue;
                }
                UUID playerId = UUID.fromString(sec.getString("player"));
                String world = sec.getString("world", "Overworld");
                double x = sec.getDouble("x");
                double y = sec.getDouble("y");
                double z = sec.getDouble("z");
                long created = sec.getLong("created");
                long expires = sec.getLong("expires");
                List<ItemStack> items = decodeItems(sec);
                DeathEscrow escrow =
                        new DeathEscrow(id, playerId, world, x, y, z, created, expires, items, status);
                byId.put(id, escrow);
                openByPlayer.put(playerId, escrow);
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "Skipping corrupt escrow " + idStr, ex);
            }
        }
    }

    static List<String> encodeItems(List<ItemStack> items) {
        List<String> encoded = new ArrayList<>();
        for (ItemStack stack : items) {
            if (DeathKeepPricing.isEmpty(stack)) {
                encoded.add("");
                continue;
            }
            encoded.add(Base64.getEncoder().encodeToString(stack.serializeAsBytes()));
        }
        return encoded;
    }

    static List<ItemStack> decodeItems(ConfigurationSection sec) {
        List<ItemStack> items = new ArrayList<>();
        if (sec.contains("items-bytes")) {
            for (String row : sec.getStringList("items-bytes")) {
                if (row == null || row.isBlank()) {
                    items.add(null);
                    continue;
                }
                try {
                    items.add(ItemStack.deserializeBytes(Base64.getDecoder().decode(row)));
                } catch (RuntimeException ex) {
                    items.add(null);
                }
            }
            return items;
        }
        List<?> rawItems = sec.getList("items");
        if (rawItems == null) {
            return items;
        }
        for (Object o : rawItems) {
            if (o == null) {
                items.add(null);
            } else if (o instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked")
                ItemStack stack = ItemStack.deserialize((Map<String, Object>) map);
                items.add(stack);
            }
        }
        return items;
    }

    private World resolveWorld(String worldName) {
        World named = Bukkit.getWorld(worldName);
        if (named != null) {
            return named;
        }
        for (World world : Bukkit.getWorlds()) {
            if (DeathCoordMessages.worldDisplayName(world).equals(worldName)) {
                return world;
            }
        }
        return null;
    }
}
