package dev.fugu.playerux;

import java.io.File;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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

/** Durable death escrow store (YAML). */
public final class DeathEscrowStore {
    @FunctionalInterface
    interface SyncPersistence {
        boolean write(YamlConfiguration yaml, File target) throws Exception;
    }

    interface ItemCodec {
        byte[] encode(ItemStack stack);

        ItemStack decode(byte[] bytes);
    }

    private static final ItemCodec DEFAULT_ITEM_CODEC =
            new ItemCodec() {
                @Override
                public byte[] encode(ItemStack stack) {
                    return stack.serializeAsBytes();
                }

                @Override
                public ItemStack decode(byte[] bytes) {
                    return ItemStack.deserializeBytes(bytes);
                }
            };

    private final JavaPlugin plugin;
    private final File storeFile;
    private final long ttlMs;
    private final SyncPersistence persistence;
    private final ItemCodec itemCodec;
    public record PendingRefund(
            UUID refundId,
            UUID playerId,
            UUID treasuryUuid,
            long minor,
            String reason,
            String idem,
            UUID escrowId,
            long createdAtMs) {}

    private final ConcurrentHashMap<UUID, DeathEscrow> openByPlayer = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, DeathEscrow> byId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, PendingRefund> pendingRefunds = new ConcurrentHashMap<>();

    public DeathEscrowStore(JavaPlugin plugin) {
        this(plugin, DeathEscrowStore::writeAtomicYaml, DEFAULT_ITEM_CODEC);
    }

    DeathEscrowStore(JavaPlugin plugin, SyncPersistence persistence) {
        this(plugin, persistence, DEFAULT_ITEM_CODEC);
    }

    DeathEscrowStore(JavaPlugin plugin, SyncPersistence persistence, ItemCodec itemCodec) {
        this.plugin = plugin;
        this.storeFile = new File(plugin.getDataFolder(), "death-escrow.yml");
        this.ttlMs = Math.max(60_000L, plugin.getConfig().getLong("deathkeep-ttl-ms", 48L * 60L * 60L * 1000L));
        this.persistence = persistence;
        this.itemCodec = itemCodec == null ? DEFAULT_ITEM_CODEC : itemCodec;
        load();
    }

    public Optional<DeathEscrow> openFor(UUID playerId) {
        DeathEscrow escrow = openByPlayer.get(playerId);
        if (escrow == null || !escrow.isOpen()) {
            return Optional.empty();
        }
        return Optional.of(escrow);
    }

    public List<DeathEscrow> paidFor(UUID playerId) {
        if (playerId == null) {
            return List.of();
        }
        List<DeathEscrow> out = new ArrayList<>();
        for (DeathEscrow escrow : byId.values()) {
            if (playerId.equals(escrow.playerId()) && escrow.status() == DeathEscrow.Status.PAID) {
                out.add(escrow);
            }
        }
        return out;
    }

    public List<DeathEscrow> allPaid() {
        List<DeathEscrow> out = new ArrayList<>();
        for (DeathEscrow escrow : byId.values()) {
            if (escrow.status() == DeathEscrow.Status.PAID) {
                out.add(escrow);
            }
        }
        return out;
    }

    public List<DeathEscrow> allOpenWithPendingAttempt() {
        List<DeathEscrow> out = new ArrayList<>();
        for (DeathEscrow escrow : byId.values()) {
            if (escrow.status() == DeathEscrow.Status.OPEN && escrow.hasPendingAttempt()) {
                out.add(escrow);
            }
        }
        return out;
    }

    private boolean hasPendingAttemptForPlayer(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        for (DeathEscrow escrow : byId.values()) {
            if (playerId.equals(escrow.playerId())
                    && escrow.status() == DeathEscrow.Status.OPEN
                    && escrow.hasPendingAttempt()) {
                return true;
            }
        }
        return false;
    }

    private boolean hasPayingEscrow(UUID playerId) {
        DeathEscrow open = openByPlayer.get(playerId);
        if (open != null && open.isPaying()) {
            return true;
        }
        for (DeathEscrow escrow : byId.values()) {
            if (playerId.equals(escrow.playerId()) && escrow.isPaying()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Persists a new escrow synchronously and atomically before returning so the caller can safely
     * remove death drops without risking item loss on crash. Returns {@code null} if persistence
     * failed or an active {@code PAYING} escrow exists (caller must leave vanilla drops intact).
     */
    public long baseTtlMs() {
        return ttlMs;
    }

    public synchronized DeathEscrow create(Player player, Location location, List<ItemStack> items) {
        return create(player, location, items, ttlMs);
    }

    public synchronized DeathEscrow create(
            Player player, Location location, List<ItemStack> items, long overrideTtlMs) {
        UUID playerId = player.getUniqueId();
        if (hasPayingEscrow(playerId)
                || hasPendingRefundForPlayer(playerId)
                || hasPendingAttemptForPlayer(playerId)) {
            return null;
        }
        DeathEscrow previous = openByPlayer.get(playerId);
        if (previous != null && previous.isOpen()) {
            if (previous.isSettled()) {
                return null;
            }
            dropAllAndClose(previous);
            if (previous.status() == DeathEscrow.Status.OPEN) {
                return null;
            }
        }
        long now = System.currentTimeMillis();
        UUID id = UUID.randomUUID();
        String worldName = location.getWorld() == null ? "world" : location.getWorld().getName();
        long effectiveTtl = Math.max(60_000L, overrideTtlMs);
        DeathEscrow escrow =
                new DeathEscrow(
                        id,
                        playerId,
                        worldName,
                        location.getX(),
                        location.getY(),
                        location.getZ(),
                        now,
                        now + effectiveTtl,
                        items,
                        DeathEscrow.Status.OPEN);
        byId.put(id, escrow);
        DeathEscrow priorOpen = openByPlayer.put(playerId, escrow);
        if (!saveSync()) {
            byId.remove(id, escrow);
            if (priorOpen != null && priorOpen.isOpen()) {
                openByPlayer.put(playerId, priorOpen);
            } else {
                openByPlayer.remove(playerId, escrow);
            }
            return null;
        }
        return escrow;
    }

    /**
     * Persists a deterministic payment attempt on an {@code OPEN} escrow before invoking Core
     * {@code chargeAsync}. Rejects overwriting an existing attempt or starting while a refund
     * for the same escrow is pending.
     */
    public synchronized boolean recordPayAttempt(
            DeathEscrow escrow, UUID attemptId, long minor, Set<Integer> indices) {
        if (escrow == null
                || attemptId == null
                || minor <= 0L
                || indices == null
                || indices.isEmpty()
                || escrow.status() != DeathEscrow.Status.OPEN
                || hasPendingRefund(escrow.escrowId())) {
            return false;
        }
        if (escrow.hasPendingAttempt()) {
            return attemptId.equals(escrow.pendingAttemptId())
                    && minor == escrow.pendingAttemptMinor()
                    && indices.equals(escrow.pendingAttemptIndicesSnapshot());
        }
        escrow.setPendingAttempt(attemptId, minor, indices);
        if (!saveSync()) {
            escrow.clearPendingAttempt();
            return false;
        }
        return true;
    }

    /** Clears a matching payment attempt after Core explicitly reports payment failure. */
    public synchronized boolean clearPayAttempt(DeathEscrow escrow, UUID expectedAttemptId) {
        if (escrow == null
                || expectedAttemptId == null
                || escrow.status() != DeathEscrow.Status.OPEN
                || hasPendingRefund(escrow.escrowId())
                || !expectedAttemptId.equals(escrow.pendingAttemptId())) {
            return false;
        }
        long prevMinor = escrow.pendingAttemptMinor();
        Set<Integer> prevIndices = escrow.pendingAttemptIndicesSnapshot();
        escrow.clearPendingAttempt();
        if (!saveSync()) {
            escrow.setPendingAttempt(expectedAttemptId, prevMinor, prevIndices);
            return false;
        }
        return true;
    }

    public synchronized boolean hasPendingRefund(UUID escrowId) {
        if (escrowId == null) {
            return false;
        }
        for (PendingRefund refund : pendingRefunds.values()) {
            if (escrowId.equals(refund.escrowId())) {
                return true;
            }
        }
        return false;
    }

    private synchronized boolean hasPendingRefundForPlayer(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        for (PendingRefund refund : pendingRefunds.values()) {
            if (playerId.equals(refund.playerId())) {
                return true;
            }
        }
        return false;
    }

    public synchronized List<PendingRefund> allPendingRefunds() {
        return List.copyOf(pendingRefunds.values());
    }

    /**
     * Enqueues a durable refund record (idempotent by {@code idem}) and persists synchronously so
     * a crash or refund failure can be retried across restarts without allowing a new charge.
     */
    public synchronized PendingRefund enqueueRefund(
            UUID playerId,
            UUID treasuryUuid,
            long minor,
            String reason,
            String idem,
            UUID escrowId) {
        if (playerId == null
                || treasuryUuid == null
                || minor <= 0L
                || idem == null
                || idem.isBlank()) {
            return null;
        }
        PendingRefund existing = pendingRefunds.get(idem);
        if (existing != null) {
            return existing;
        }
        String normalizedReason = (reason == null || reason.isBlank()) ? "deathkeep" : reason;
        PendingRefund created =
                new PendingRefund(
                        UUID.randomUUID(),
                        playerId,
                        treasuryUuid,
                        minor,
                        normalizedReason,
                        idem,
                        escrowId,
                        System.currentTimeMillis());
        pendingRefunds.put(idem, created);
        if (!saveSync()) {
            plugin.getLogger()
                    .warning("Failed to persist pending deathkeep refund " + idem + "; keeping in memory for retry");
        }
        return created;
    }

    /**
     * Removes a completed refund from the durable queue and clears the matching
     * {@code pendingAttempt} on the {@code OPEN} escrow in the same atomic save.
     */
    public synchronized boolean completeRefund(PendingRefund refund) {
        if (refund == null || refund.idem() == null) {
            return false;
        }
        PendingRefund removed = pendingRefunds.remove(refund.idem());
        if (removed == null) {
            return false;
        }
        DeathEscrow escrow = removed.escrowId() == null ? null : byId.get(removed.escrowId());
        boolean clearedAttempt = false;
        UUID prevAttemptId = null;
        long prevAttemptMinor = 0L;
        Set<Integer> prevAttemptIndices = Set.of();
        if (escrow != null
                && escrow.status() == DeathEscrow.Status.OPEN
                && removed.idem().equals(escrow.pendingAttemptIdem())) {
            prevAttemptId = escrow.pendingAttemptId();
            prevAttemptMinor = escrow.pendingAttemptMinor();
            prevAttemptIndices = escrow.pendingAttemptIndicesSnapshot();
            escrow.clearPendingAttempt();
            clearedAttempt = true;
        }
        if (!saveSync()) {
            pendingRefunds.putIfAbsent(removed.idem(), removed);
            if (clearedAttempt) {
                escrow.setPendingAttempt(prevAttemptId, prevAttemptMinor, prevAttemptIndices);
            }
            return false;
        }
        return true;
    }

    /**
     * Stage 1 of crash-atomic payout: transitions {@code OPEN -> PAID}, snapshots paid indices,
     * and persists synchronously before any item delivery or drop. Returns {@code false} (rolling
     * back to {@code OPEN} with {@code settled=true} and preserving {@code pendingAttempt}) if
     * persistence fails.
     */
    public boolean markPaid(DeathEscrow escrow, Set<Integer> paidIndices) {
        if (escrow == null || paidIndices == null || paidIndices.isEmpty()) {
            return false;
        }
        synchronized (this) {
            if (escrow.status() != DeathEscrow.Status.OPEN) {
                return false;
            }
            escrow.markPaid(paidIndices);
            if (!saveSync()) {
                escrow.revertPaidToOpenKeepSettled();
                openByPlayer.putIfAbsent(escrow.playerId(), escrow);
                return false;
            }
            escrow.clearPendingAttempt();
            openByPlayer.remove(escrow.playerId(), escrow);
            return true;
        }
    }

    /**
     * Stage 3 of crash-atomic payout: transitions {@code PAID -> CLOSED} once all paid items are
     * delivered and unselected items handled, then removes from durable YAML.
     */
    public boolean closePaidIfComplete(DeathEscrow escrow) {
        if (escrow == null) {
            return false;
        }
        synchronized (this) {
            if (escrow.status() != DeathEscrow.Status.PAID || !escrow.isReadyToClose()) {
                return false;
            }
            escrow.markClosed();
            if (!saveSync()) {
                escrow.revertClosedToPaid();
                return false;
            }
            openByPlayer.remove(escrow.playerId(), escrow);
            byId.remove(escrow.escrowId(), escrow);
            return true;
        }
    }

    /** Pay success: persist CLOSED synchronously before dropping unselected items. */
    public boolean closeAfterPaid(DeathEscrow escrow) {
        return closeAfterPaid(escrow, escrow == null ? Set.of() : escrow.selectedIndicesSnapshot(), null);
    }

    /** Pay success using the immutable index snapshot captured at payment start. */
    public boolean closeAfterPaid(DeathEscrow escrow, Set<Integer> paidIndices) {
        return closeAfterPaid(escrow, paidIndices, null);
    }

    /**
     * Legacy synchronous close helper: persists {@code PAID} first, unlocks/drops unselected items,
     * and only removes from store once persistence succeeds.
     */
    public boolean closeAfterPaid(
            DeathEscrow escrow, Set<Integer> paidIndices, Location fallbackDropLoc) {
        if (!markPaid(escrow, paidIndices)) {
            return false;
        }
        for (Integer idx : escrow.paidIndicesSnapshot()) {
            escrow.markItemDelivered(idx);
        }
        List<ItemStack> unselected = escrow.unselectedItems(paidIndices);
        if (unselected.isEmpty()) {
            escrow.markUnselectedDropped();
        } else if (canDropAt(escrow, fallbackDropLoc) && escrow.markUnselectedDropped()) {
            if (saveSync()) {
                BagSoftDep.unlockEscrow(unselected);
                dropItems(escrow, unselected, fallbackDropLoc);
            } else {
                escrow.revertUnselectedDropped();
            }
        }
        if (escrow.isReadyToClose()) {
            return closePaidIfComplete(escrow);
        }
        saveSync();
        return true;
    }

    /** Close / expire / replaced: drop every unpaid item (deferred if paying or world unloaded). */
    public void dropAllAndClose(DeathEscrow escrow) {
        if (escrow == null
                || escrow.isPaying()
                || escrow.hasPendingAttempt()
                || hasPendingRefund(escrow.escrowId())) {
            return;
        }
        List<ItemStack> all = escrow.allItems();
        if (!all.isEmpty() && resolveWorld(escrow.worldName()) == null) {
            plugin.getLogger()
                    .warning(
                            "deathkeep close deferred — unknown world "
                                    + escrow.worldName()
                                    + " for escrow "
                                    + escrow.escrowId());
            return;
        }
        if (!escrow.trySettle()) {
            return;
        }
        synchronized (this) {
            escrow.markClosed();
            if (!saveSync()) {
                escrow.revertClosedKeepSettled();
                openByPlayer.putIfAbsent(escrow.playerId(), escrow);
                return;
            }
            openByPlayer.remove(escrow.playerId(), escrow);
        }
        BagSoftDep.unlockEscrow(escrow.items());
        dropItems(escrow, all, null);
    }

    public void finalizeEscrow(DeathEscrow escrow, boolean ignored) {
        dropAllAndClose(escrow);
    }

    boolean canDropAt(DeathEscrow escrow, Location fallbackLoc) {
        return escrow != null
                && (resolveWorld(escrow.worldName()) != null
                        || (fallbackLoc != null && fallbackLoc.getWorld() != null));
    }

    public void dropItems(DeathEscrow escrow, List<ItemStack> stacks) {
        dropItems(escrow, stacks, null);
    }

    private record DropTarget(World world, Location location) {}

    private DropTarget resolveDropTarget(DeathEscrow escrow, Location fallbackLoc) {
        if (escrow == null) {
            return null;
        }
        World world = resolveWorld(escrow.worldName());
        if (world != null) {
            return new DropTarget(world, escrow.toLocation(world));
        }
        if (fallbackLoc != null && fallbackLoc.getWorld() != null) {
            return new DropTarget(fallbackLoc.getWorld(), fallbackLoc.clone());
        }
        return null;
    }

    private static void dropStacksAt(DropTarget target, List<ItemStack> stacks) {
        for (ItemStack stack : stacks) {
            if (DeathKeepPricing.isEmpty(stack)) {
                continue;
            }
            target.world().dropItemNaturally(target.location(), stack.clone());
        }
    }

    World resolveDropWorld(DeathEscrow escrow, Location fallbackLoc) {
        DropTarget target = resolveDropTarget(escrow, fallbackLoc);
        return target == null ? null : target.world();
    }

    Item dropSingleItemSync(DeathEscrow escrow, ItemStack stack, Location fallbackLoc) {
        if (DeathKeepPricing.isEmpty(stack)) {
            return null;
        }
        DropTarget target = resolveDropTarget(escrow, fallbackLoc);
        if (target == null) {
            plugin.getLogger()
                    .warning(
                            "deathkeep drop skipped — unknown world "
                                    + (escrow == null ? "null" : escrow.worldName()));
            return null;
        }
        return target.world().dropItemNaturally(target.location(), stack.clone());
    }

    /** Drops {@code stacks} synchronously on the main thread when already primary. */
    public boolean dropItemsSync(DeathEscrow escrow, List<ItemStack> stacks, Location fallbackLoc) {
        if (stacks == null || stacks.isEmpty()) {
            return true;
        }
        DropTarget target = resolveDropTarget(escrow, fallbackLoc);
        if (target == null) {
            plugin.getLogger()
                    .warning(
                            "deathkeep drop skipped — unknown world "
                                    + (escrow == null ? "null" : escrow.worldName()));
            return false;
        }
        if (!Bukkit.isPrimaryThread()) {
            PluginTasks.runSync(plugin, () -> dropStacksAt(target, stacks));
            return true;
        }
        dropStacksAt(target, stacks);
        return true;
    }

    public boolean dropItems(DeathEscrow escrow, List<ItemStack> stacks, Location fallbackLoc) {
        if (stacks == null || stacks.isEmpty()) {
            return true;
        }
        DropTarget target = resolveDropTarget(escrow, fallbackLoc);
        if (target == null) {
            plugin.getLogger()
                    .warning("deathkeep drop skipped — unknown world " + escrow.worldName());
            return false;
        }
        PluginTasks.runSync(plugin, () -> dropStacksAt(target, stacks));
        return true;
    }

    public void expireSweep() {
        long now = System.currentTimeMillis();
        List<DeathEscrow> expired = new ArrayList<>();
        for (DeathEscrow escrow : byId.values()) {
            if (escrow.status() == DeathEscrow.Status.OPEN
                    && !escrow.isPaying()
                    && !escrow.hasPendingAttempt()
                    && !hasPendingRefund(escrow.escrowId())
                    && now >= escrow.expiresAtMs()) {
                expired.add(escrow);
            }
        }
        for (DeathEscrow escrow : expired) {
            dropAllAndClose(escrow);
        }
    }

    public void saveAsync() {
        PluginTasks.runAsync(plugin, this::saveSync);
    }

    public synchronized boolean saveSync() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (DeathEscrow escrow : byId.values()) {
            if (escrow.status() != DeathEscrow.Status.OPEN
                    && escrow.status() != DeathEscrow.Status.PAID) {
                continue;
            }
            String base = "escrows." + escrow.escrowId();
            yaml.set(base + ".player", escrow.playerId().toString());
            yaml.set(base + ".world", escrow.worldName());
            yaml.set(base + ".x", escrow.x());
            yaml.set(base + ".y", escrow.y());
            yaml.set(base + ".z", escrow.z());
            yaml.set(base + ".created", escrow.createdAtMs());
            yaml.set(base + ".expires", escrow.expiresAtMs());
            yaml.set(base + ".status", escrow.status().name());
            yaml.set(base + ".items-bytes", encodeItems(escrow.items(), itemCodec));
            if (escrow.status() == DeathEscrow.Status.OPEN && escrow.hasPendingAttempt()) {
                yaml.set(base + ".pending-attempt.id", escrow.pendingAttemptId().toString());
                yaml.set(base + ".pending-attempt.minor", escrow.pendingAttemptMinor());
                yaml.set(
                        base + ".pending-attempt.indices",
                        new ArrayList<>(escrow.pendingAttemptIndicesSnapshot()));
            }
            if (escrow.status() == DeathEscrow.Status.PAID) {
                yaml.set(base + ".paid-indices", new ArrayList<>(escrow.paidIndicesSnapshot()));
                yaml.set(
                        base + ".delivered-indices",
                        new ArrayList<>(escrow.deliveredIndicesSnapshot()));
                yaml.set(base + ".unselected-dropped", escrow.isUnselectedDropped());
            }
        }
        for (PendingRefund refund : pendingRefunds.values()) {
            String base = "pending-refunds." + refund.refundId();
            yaml.set(base + ".player", refund.playerId().toString());
            yaml.set(base + ".treasury", refund.treasuryUuid().toString());
            yaml.set(base + ".minor", refund.minor());
            yaml.set(base + ".reason", refund.reason());
            yaml.set(base + ".idem", refund.idem());
            if (refund.escrowId() != null) {
                yaml.set(base + ".escrow-id", refund.escrowId().toString());
            }
            yaml.set(base + ".created", refund.createdAtMs());
        }
        try {
            return persistence.write(yaml, storeFile);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to save death escrow", ex);
            return false;
        }
    }

    private static boolean writeAtomicYaml(YamlConfiguration yaml, File target) throws Exception {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmp = new File(parent, target.getName() + ".tmp");
        yaml.save(tmp);
        try {
            Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return true;
    }

    private void load() {
        if (!storeFile.exists()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(storeFile);
        ConfigurationSection root = yaml.getConfigurationSection("escrows");
        if (root != null) {
            for (String idStr : root.getKeys(false)) {
                try {
                    UUID id = UUID.fromString(idStr);
                    ConfigurationSection sec = root.getConfigurationSection(idStr);
                    if (sec == null) {
                        continue;
                    }
                    UUID playerId = UUID.fromString(sec.getString("player"));
                    String world = sec.getString("world", "Overworld");
                    double x = sec.getDouble("x");
                    double y = sec.getDouble("y");
                    double z = sec.getDouble("z");
                    long created = sec.getLong("created");
                    long expires = sec.getLong("expires");
                    DeathEscrow.Status status =
                            DeathEscrow.Status.valueOf(sec.getString("status", "OPEN"));
                    List<ItemStack> items = decodeItems(sec, itemCodec);
                    Set<Integer> paidIndices = new LinkedHashSet<>(sec.getIntegerList("paid-indices"));
                    Set<Integer> deliveredIndices =
                            new LinkedHashSet<>(sec.getIntegerList("delivered-indices"));
                    boolean unselectedDropped = sec.getBoolean("unselected-dropped", false);
                    DeathEscrow escrow =
                            new DeathEscrow(
                                    id,
                                    playerId,
                                    world,
                                    x,
                                    y,
                                    z,
                                    created,
                                    expires,
                                    items,
                                    status,
                                    paidIndices,
                                    deliveredIndices,
                                    unselectedDropped);
                    ConfigurationSection attemptSec = sec.getConfigurationSection("pending-attempt");
                    if (escrow.status() == DeathEscrow.Status.OPEN && attemptSec != null) {
                        String attemptIdRaw = attemptSec.getString("id");
                        if (attemptIdRaw != null && !attemptIdRaw.isBlank()) {
                            escrow.setPendingAttempt(
                                    UUID.fromString(attemptIdRaw),
                                    attemptSec.getLong("minor"),
                                    new LinkedHashSet<>(attemptSec.getIntegerList("indices")));
                        }
                    }
                    if (escrow.status() == DeathEscrow.Status.OPEN
                            || escrow.status() == DeathEscrow.Status.PAID) {
                        byId.put(id, escrow);
                        if (escrow.isOpen()) {
                            openByPlayer.put(playerId, escrow);
                        }
                    }
                } catch (RuntimeException ex) {
                    plugin.getLogger().log(Level.WARNING, "Skipping corrupt escrow " + idStr, ex);
                }
            }
        }
        ConfigurationSection refundRoot = yaml.getConfigurationSection("pending-refunds");
        if (refundRoot != null) {
            for (String refundIdStr : refundRoot.getKeys(false)) {
                try {
                    UUID refundId = UUID.fromString(refundIdStr);
                    ConfigurationSection sec = refundRoot.getConfigurationSection(refundIdStr);
                    if (sec == null) {
                        continue;
                    }
                    UUID playerId = UUID.fromString(sec.getString("player"));
                    UUID treasuryUuid = UUID.fromString(sec.getString("treasury"));
                    long minor = sec.getLong("minor");
                    String reason = sec.getString("reason", "deathkeep");
                    String idem = sec.getString("idem");
                    if (minor <= 0L || idem == null || idem.isBlank()) {
                        continue;
                    }
                    String escrowIdRaw = sec.getString("escrow-id");
                    UUID escrowId =
                            (escrowIdRaw == null || escrowIdRaw.isBlank())
                                    ? null
                                    : UUID.fromString(escrowIdRaw);
                    long created = sec.getLong("created");
                    pendingRefunds.putIfAbsent(
                            idem,
                            new PendingRefund(
                                    refundId,
                                    playerId,
                                    treasuryUuid,
                                    minor,
                                    reason,
                                    idem,
                                    escrowId,
                                    created));
                } catch (RuntimeException ex) {
                    plugin.getLogger()
                            .log(Level.WARNING, "Skipping corrupt pending refund " + refundIdStr, ex);
                }
            }
        }
    }

    static List<String> encodeItems(List<ItemStack> items) {
        return encodeItems(items, DEFAULT_ITEM_CODEC);
    }

    static List<String> encodeItems(List<ItemStack> items, ItemCodec codec) {
        List<String> encoded = new ArrayList<>();
        for (ItemStack stack : items) {
            if (DeathKeepPricing.isEmpty(stack)) {
                encoded.add("");
                continue;
            }
            encoded.add(Base64.getEncoder().encodeToString(codec.encode(stack)));
        }
        return encoded;
    }

    static List<ItemStack> decodeItems(ConfigurationSection sec) {
        return decodeItems(sec, DEFAULT_ITEM_CODEC);
    }

    static List<ItemStack> decodeItems(ConfigurationSection sec, ItemCodec codec) {
        List<ItemStack> items = new ArrayList<>();
        if (sec.contains("items-bytes")) {
            for (String row : sec.getStringList("items-bytes")) {
                if (row == null || row.isBlank()) {
                    items.add(null);
                    continue;
                }
                try {
                    items.add(codec.decode(Base64.getDecoder().decode(row)));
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
