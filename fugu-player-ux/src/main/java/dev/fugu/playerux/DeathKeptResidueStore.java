package dev.fugu.playerux;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Durable pending store for boss-residue stacks pulled from death drops (B-251 Lane C2).
 *
 * <p>Death-keep behaviour: residue removed from {@code PlayerDeathEvent} drops is stashed here
 * only when the synchronous save succeeds (so a restart between death and respawn cannot lose
 * it); when that save fails this call's additions are rolled back and the original stacks are
 * returned to the caller, whose ground-drop fallback keeps them recoverable across a crash.
 * The delivery-retry path is the exception: {@link #restash(UUID, List)} re-holds leftover
 * stacks that did not fit the inventory and keeps them in memory even when its save fails
 * (the stacks were already removed from the store once by {@link #takeForDelivery(UUID)}, so
 * rolling them back would lose them outright; the next {@link #saveSync()} — including the
 * onDisable flush — or the next delivery attempt persists/distributes them instead, and
 * in-memory holding cannot double-deliver within the same process). Stashed residue is
 * returned on respawn/join. Delivery is <b>save-then-distribute</b>:
 * {@link #takeForDelivery(UUID)} removes
 * the player's entries and persists that removal <em>before</em> returning the stacks, so the
 * same residue can never be handed out twice across a crash. If the removal cannot be persisted
 * the entries are restored in memory and nothing is returned (retry on the next join/respawn).
 * Entries that fail to decode are preserved verbatim and retried next time, never dropped.
 *
 * <p><b>Known crash-window trade-off (accepted, B-251 P11):</b> because removal is persisted
 * before distribution, a process crash between that save and the actual inventory hand-out
 * loses the residue instead of duplicating it. Duplication (item forgery) is treated as worse
 * than this narrow loss window; undoing it would need a two-phase delivered-marker protocol.
 * Likewise, headless unit tests cannot exercise the real Paper {@code serializeAsBytes} codec
 * (no live server), so PDC preservation is verified through the injected-codec generic core
 * plus the production escrow mechanism already proven in {@link DeathEscrowStore}.
 *
 * <p>Generic over the stack type with an injected {@link Codec} (house precedent: {@code
 * DeathKeepPricing.AppraisalItem} / Koma pending codec), so headless unit tests drive the exact
 * persistence core with fake stacks while production uses the Paper Base64 {@code
 * ItemStack#serializeAsBytes()} codec — the same mechanism {@link DeathEscrowStore} already
 * relies on for escrow durability. File: {@code plugins/FuguPlayerUx/death-kept-residues.yml},
 * written via {@link DeathEscrowStore#writeTextIfNewer} (temp file + atomic move).
 */
public final class DeathKeptResidueStore<T> {
    public static final String FILE_NAME = "death-kept-residues.yml";

    /** Stack <-> encoded-string codec. Production: Base64 of Paper {@code serializeAsBytes()}. */
    public record Codec<T>(Function<T, String> encode, Function<String, T> decode) {}

    private final Path storePath;
    private final Logger logger;
    private final Codec<T> codec;
    private final Object writeLock = new Object();
    private final AtomicLong saveSeq = new AtomicLong(0L);
    private final long[] lastWrittenSeq = {0L};
    // Encoded entries as loaded/stashed; decode happens only at delivery so undecodable
    // entries survive reloads and re-saves byte-for-byte instead of being silently dropped.
    private final Map<UUID, List<String>> pendingEncoded = new LinkedHashMap<>();
    // True when a corrupt file could not be moved aside: saves are refused (fail-closed) so the
    // original bytes are never overwritten with an empty state.
    private boolean degraded;

    public DeathKeptResidueStore(Path storePath, Logger logger, Codec<T> codec) {
        this.storePath = Objects.requireNonNull(storePath, "storePath");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.codec = Objects.requireNonNull(codec, "codec");
        load();
    }

    /** Production store backed by {@code plugins/FuguPlayerUx/death-kept-residues.yml}. */
    public static DeathKeptResidueStore<ItemStack> paper(JavaPlugin plugin) {
        Objects.requireNonNull(plugin, "plugin");
        Codec<ItemStack> paperCodec =
                new Codec<>(
                        stack ->
                                Base64.getEncoder()
                                        .encodeToString(stack.clone().serializeAsBytes()),
                        encoded ->
                                ItemStack.deserializeBytes(
                                        Base64.getDecoder().decode(encoded)));
        return new DeathKeptResidueStore<>(
                plugin.getDataFolder().toPath().resolve(FILE_NAME),
                plugin.getLogger(),
                paperCodec);
    }

    /**
     * Adds stacks to the player's pending list and persists immediately (synchronous).
     *
     * <p>If the synchronous save fails, this call's additions are rolled back out of the
     * in-memory pending list (pre-existing entries for this or any other player are untouched)
     * and every stack encoded by this call is reported as a failure below, alongside any
     * encode failures. Keeping the entries only in memory would lose residue already removed
     * from the death drops if the process crashes before the next flush (B-251 patrol P2).
     *
     * @return stacks that could NOT be encoded/stored (encode threw or produced blank output,
     *         or the synchronous save failed). Callers must not discard these: on death they go
     *         back into the vanilla drops so the player can pick them up (B-251 P11
     *         encode/save-failure fallback). Delivery-retry re-stashing uses {@link
     *         #restash(UUID, List)} instead, which retains entries in memory on save failure.
     */
    public synchronized List<T> stash(UUID playerId, List<T> stacks) {
        return stashInternal(playerId, stacks, false);
    }

    /**
     * Re-holds stacks that {@link #takeForDelivery(UUID)} already handed out once but that
     * could not be given to the player (inventory full during delivery retry).
     *
     * <p>Unlike {@link #stash(UUID, List)} — whose caller ground-drops rolled-back stacks —
     * a failed synchronous save here must NOT roll back: the removal was already persisted
     * by {@code takeForDelivery}, so dropping the in-memory entries would lose the residue
     * immediately. Instead the encoded entries stay pending in memory (logged at SEVERE)
     * and the next {@link #saveSync()} (onDisable flush included) or the next
     * join/respawn {@code takeForDelivery} persists and re-delivers them. Holding them in
     * memory cannot double-deliver within the same process, and {@code takeForDelivery}'s
     * save-then-distribute rule is unchanged.
     *
     * @return only the stacks that could not be encoded at all (encode threw or produced
     *         blank output) and therefore cannot be retained; save-failed stacks are
     *         retained in memory and are not reported here.
     */
    public synchronized List<T> restash(UUID playerId, List<T> stacks) {
        return stashInternal(playerId, stacks, true);
    }

    private List<T> stashInternal(UUID playerId, List<T> stacks, boolean retainOnSaveFailure) {
        if (playerId == null || stacks == null || stacks.isEmpty()) {
            return List.of();
        }
        List<String> encoded = new ArrayList<>(stacks.size());
        List<T> encodedStacks = new ArrayList<>(stacks.size());
        List<T> failures = new ArrayList<>();
        for (T stack : stacks) {
            if (stack == null) {
                continue;
            }
            try {
                String value = codec.encode().apply(stack);
                if (value != null && !value.isBlank()) {
                    encoded.add(value);
                    encodedStacks.add(stack);
                } else {
                    failures.add(stack);
                }
            } catch (RuntimeException ex) {
                logger.log(Level.SEVERE, "death-kept residue encode failed player=" + playerId, ex);
                failures.add(stack);
            }
        }
        if (!encoded.isEmpty()) {
            List<String> pending =
                    pendingEncoded.computeIfAbsent(playerId, id -> new ArrayList<>());
            int appendedAt = pending.size();
            pending.addAll(encoded);
            if (!saveSyncInternal()) {
                if (retainOnSaveFailure) {
                    // Delivery-retry re-stash: takeForDelivery already persisted the removal,
                    // so rolling back would lose these stacks outright. Keep them pending in
                    // memory instead; the next saveSync() (onDisable flush included) or the
                    // next delivery attempt persists/re-delivers them. No double delivery is
                    // possible while they are only held here.
                    logger.log(
                            Level.SEVERE,
                            "death-kept residue re-stash could not be persisted (save failed);"
                                    + " retaining in memory for next flush/delivery retry player="
                                    + playerId
                                    + " count="
                                    + encodedStacks.size());
                } else {
                    // Roll back exactly this call's additions (fail-safe): the caller returns the
                    // original stacks to the ground drops, so a crash before the next flush cannot
                    // lose residue already removed from the drops. Prior pending entries stay intact.
                    pending.subList(appendedAt, pending.size()).clear();
                    if (pending.isEmpty()) {
                        pendingEncoded.remove(playerId);
                    }
                    failures.addAll(encodedStacks);
                    logger.warning(
                            "death-kept residue stash rolled back (save failed); stacks returned"
                                    + " to caller player="
                                    + playerId
                                    + " count="
                                    + encodedStacks.size());
                }
            }
        }
        return List.copyOf(failures);
    }

    /**
     * Removes the player's pending entries, persists the removal, and only then returns the
     * decoded stacks for distribution (save-then-distribute, no double delivery). Undecodable
     * entries stay pending for a later retry. When the removal cannot be persisted, everything
     * is restored in memory and an empty list is returned so nothing is distributed yet.
     */
    public synchronized List<T> takeForDelivery(UUID playerId) {
        if (playerId == null) {
            return List.of();
        }
        List<String> raws = pendingEncoded.get(playerId);
        if (raws == null || raws.isEmpty()) {
            return List.of();
        }
        List<T> decoded = new ArrayList<>(raws.size());
        List<String> remain = new ArrayList<>();
        for (String raw : raws) {
            T stack = null;
            try {
                stack = codec.decode().apply(raw);
            } catch (RuntimeException ex) {
                logger.log(
                        Level.WARNING,
                        "death-kept residue decode failed player=" + playerId + " (preserving entry)",
                        ex);
            }
            if (stack == null) {
                remain.add(raw);
            } else {
                decoded.add(stack);
            }
        }
        if (remain.isEmpty()) {
            pendingEncoded.remove(playerId);
        } else {
            pendingEncoded.put(playerId, remain);
        }
        if (!saveSyncInternal()) {
            // Removal was not persisted: restore everything and distribute nothing this time.
            pendingEncoded.put(playerId, new ArrayList<>(raws));
            logger.warning("death-kept residue delivery deferred (save failed) player=" + playerId);
            return List.of();
        }
        return List.copyOf(decoded);
    }

    public synchronized boolean hasPending(UUID playerId) {
        return playerId != null && !pendingEncoded.getOrDefault(playerId, List.of()).isEmpty();
    }

    synchronized int pendingEncodedCount(UUID playerId) {
        return playerId == null ? 0 : pendingEncoded.getOrDefault(playerId, List.of()).size();
    }

    /** Test seam (Koma {@code *ForTest} precedent): forces degraded mode without filesystem tricks. */
    synchronized void markDegradedForTest() {
        degraded = true;
    }

    synchronized boolean isDegradedForTest() {
        return degraded;
    }

    /** Flushes the current pending state to disk (used on plugin disable). */
    public synchronized boolean saveSync() {
        return saveSyncInternal();
    }

    private boolean saveSyncInternal() {
        if (degraded) {
            return false;
        }
        long seq = saveSeq.incrementAndGet();
        Map<UUID, List<String>> snapshot = new LinkedHashMap<>();
        pendingEncoded.forEach((id, raws) -> snapshot.put(id, List.copyOf(raws)));
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, List<String>> entry : snapshot.entrySet()) {
            yaml.set("players." + entry.getKey() + ".items-bytes", entry.getValue());
        }
        try {
            return DeathEscrowStore.writeTextIfNewer(
                    storePath, seq, lastWrittenSeq, writeLock, yaml.saveToString());
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.WARNING, "Failed to save death-kept residues", ex);
            return false;
        }
    }

    private void load() {
        if (!Files.exists(storePath)) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(Files.readString(storePath, StandardCharsets.UTF_8));
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            logger.log(Level.WARNING, "Corrupt " + FILE_NAME + " detected; backing up before continuing", ex);
            backupCorrupt();
            return;
        }
        ConfigurationSection players = yaml.getConfigurationSection("players");
        if (players == null) {
            return;
        }
        for (String playerStr : players.getKeys(false)) {
            try {
                UUID playerId = UUID.fromString(playerStr);
                ConfigurationSection sec = players.getConfigurationSection(playerStr);
                if (sec == null) {
                    continue;
                }
                List<String> raws = new ArrayList<>();
                for (String raw : sec.getStringList("items-bytes")) {
                    if (raw != null && !raw.isBlank()) {
                        raws.add(raw);
                    }
                }
                if (!raws.isEmpty()) {
                    pendingEncoded.put(playerId, raws);
                }
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "Skipping corrupt death-kept residue entry " + playerStr, ex);
            }
        }
    }

    /** Moves the corrupt store aside to {@code death-kept-residues.yml.corrupt-<ts>} (never overwrites it with empty state). */
    private void backupCorrupt() {
        try {
            Path backup =
                    storePath.resolveSibling(FILE_NAME + ".corrupt-" + System.currentTimeMillis());
            Files.move(storePath, backup, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            degraded = true;
            logger.log(Level.SEVERE, "Failed to back up corrupt " + FILE_NAME + "; refusing to overwrite it", ex);
        }
    }
}
