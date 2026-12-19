package dev.fugu.jukebox.store;

import dev.fugu.jukebox.core.protocol.StrictJson;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Server-authoritative physical jukebox instance registry enforcing exactly-once
 * ownership and PLACED/CARRIED/RECOVERY/CONSUMED transitions (JB-02 [P0]).
 *
 * All state transitions persist crash-atomically to disk BEFORE callers mutate
 * world blocks or player inventories.
 */
public final class JukeboxRegistry {
    public enum State {
        PLACED,
        CARRIED,
        RECOVERY,
        CONSUMED
    }

    public record BlockKey(UUID worldUuid, int x, int y, int z) {
        public BlockKey {
            Objects.requireNonNull(worldUuid, "worldUuid");
        }

        public int chunkX() {
            return x >> 4;
        }

        public int chunkZ() {
            return z >> 4;
        }
    }

    public record JukeboxInstance(
            UUID instanceId,
            UUID ownerUuid,
            State state,
            long version,
            String nonce,
            UUID worldUuid,
            int blockX,
            int blockY,
            int blockZ,
            String activeTrackId,
            String activeAlbumId,
            int albumIndex,
            long positionMs,
            boolean paused,
            long updatedAtMs
    ) {
        public JukeboxInstance {
            Objects.requireNonNull(instanceId, "instanceId");
            Objects.requireNonNull(ownerUuid, "ownerUuid");
            Objects.requireNonNull(state, "state");
            if (version < 1L) {
                throw new IllegalArgumentException("version must be >= 1");
            }
            nonce = nonce == null ? "" : nonce;
            activeTrackId = activeTrackId == null ? "" : activeTrackId;
            activeAlbumId = activeAlbumId == null ? "" : activeAlbumId;
            albumIndex = Math.max(0, albumIndex);
            positionMs = Math.max(0L, positionMs);
        }

        public BlockKey blockKey() {
            return worldUuid == null ? null : new BlockKey(worldUuid, blockX, blockY, blockZ);
        }

        public boolean isOwnedBy(UUID actorUuid) {
            return actorUuid != null && ownerUuid.equals(actorUuid);
        }
    }

    public record TransitionResult(boolean ok, String error, JukeboxInstance instance, boolean alreadyInState) {
        public static TransitionResult success(JukeboxInstance inst) {
            return new TransitionResult(true, "", inst, false);
        }

        public static TransitionResult idempotent(JukeboxInstance inst) {
            return new TransitionResult(true, "", inst, true);
        }

        public static TransitionResult fail(String error) {
            return new TransitionResult(false, error, null, false);
        }
    }

    private final Path storageFile;
    private volatile Map<UUID, JukeboxInstance> byId = new LinkedHashMap<>();
    private volatile Map<BlockKey, UUID> byBlock = new HashMap<>();
    private long loadGeneration;
    private boolean loadedSuccessfully;

    public JukeboxRegistry(Path storageFile) {
        this.storageFile = Objects.requireNonNull(storageFile, "storageFile").toAbsolutePath().normalize();
    }

    /** Monotonically increasing generation, incremented only on a successful {@link #load()}. */
    public synchronized long loadGeneration() {
        return loadGeneration;
    }

    /** True only when the most recent {@link #load()} completed successfully. */
    public synchronized boolean isLoadedSuccessfully() {
        return loadedSuccessfully;
    }

    public synchronized void load() throws IOException {
        Map<UUID, JukeboxInstance> stagedById = new LinkedHashMap<>();
        Map<BlockKey, UUID> stagedByBlock = new HashMap<>();
        try {
            if (Files.isRegularFile(storageFile)) {
                for (Map<String, Object> m : AtomicFileStore.readNdjson(storageFile)) {
                    JukeboxInstance inst = fromMap(m);
                    stagedById.put(inst.instanceId(), inst);
                    if (inst.state() == State.PLACED && inst.worldUuid() != null) {
                        stagedByBlock.put(inst.blockKey(), inst.instanceId());
                    }
                }
            }
        } catch (IOException ex) {
            loadedSuccessfully = false;
            loadGeneration = 0;
            throw ex;
        } catch (RuntimeException ex) {
            loadedSuccessfully = false;
            loadGeneration = 0;
            throw new IOException(
                    "Corrupt jukebox registry record in " + storageFile.getFileName() + ": " + ex.getMessage(),
                    ex);
        }
        // Single atomic swap (under this monitor) only after every row validated.
        byId = stagedById;
        byBlock = stagedByBlock;
        loadedSuccessfully = true;
        loadGeneration++;
    }

    public synchronized boolean canModify(JukeboxInstance inst, UUID actorUuid, boolean isAdmin) {
        if (inst == null || actorUuid == null) {
            return false;
        }
        return isAdmin || inst.ownerUuid().equals(actorUuid);
    }

    public synchronized Optional<JukeboxInstance> findById(UUID instanceId) {
        return instanceId == null ? Optional.empty() : Optional.ofNullable(byId.get(instanceId));
    }

    /**
     * Pure read (B-243a Wave 1b-2): whether {@code (world,x,y,z)} is a placed jukebox body cell
     * or the support cell directly below a placed jukebox. Reads the {@code byBlock} index only.
     */
    public synchronized boolean isProtectedBlock(UUID worldUuid, int x, int y, int z) {
        if (worldUuid == null) {
            return false;
        }
        if (byBlock.containsKey(new BlockKey(worldUuid, x, y, z))) {
            return true;
        }
        return byBlock.containsKey(new BlockKey(worldUuid, x, y + 1, z));
    }

    /** Pure read (B-243a Wave 1b-2): placed jukebox body or its under-support at {@code key}. */
    public synchronized boolean isProtectedBlock(BlockKey key) {
        return key != null && isProtectedBlock(key.worldUuid(), key.x(), key.y(), key.z());
    }

    public synchronized Optional<JukeboxInstance> findByBlock(BlockKey key) {
        if (key == null) {
            return Optional.empty();
        }
        UUID id = byBlock.get(key);
        return id == null ? Optional.empty() : Optional.ofNullable(byId.get(id));
    }

    public synchronized Optional<JukeboxInstance> findCarriedByOwner(UUID ownerUuid) {
        if (ownerUuid == null) {
            return Optional.empty();
        }
        for (JukeboxInstance inst : byId.values()) {
            if (inst.state() == State.CARRIED && inst.ownerUuid().equals(ownerUuid)) {
                return Optional.of(inst);
            }
        }
        return Optional.empty();
    }

    public synchronized List<JukeboxInstance> findRecoveryByOwner(UUID ownerUuid) {
        if (ownerUuid == null) {
            return List.of();
        }
        List<JukeboxInstance> out = new ArrayList<>();
        for (JukeboxInstance inst : byId.values()) {
            if (inst.state() == State.RECOVERY && inst.ownerUuid().equals(ownerUuid)) {
                out.add(inst);
            }
        }
        return out;
    }

    public synchronized List<JukeboxInstance> findPlacedInChunk(UUID worldUuid, int chunkX, int chunkZ) {
        if (worldUuid == null) {
            return List.of();
        }
        List<JukeboxInstance> out = new ArrayList<>();
        for (JukeboxInstance inst : byId.values()) {
            if (inst.state() == State.PLACED
                    && worldUuid.equals(inst.worldUuid())
                    && (inst.blockX() >> 4) == chunkX
                    && (inst.blockZ() >> 4) == chunkZ) {
                out.add(inst);
            }
        }
        return out;
    }

    public synchronized List<JukeboxInstance> findAllActive() {
        List<JukeboxInstance> out = new ArrayList<>();
        for (JukeboxInstance inst : byId.values()) {
            if (inst.state() != State.CONSUMED) {
                out.add(inst);
            }
        }
        return out;
    }

    public synchronized JukeboxInstance registerPlaced(UUID ownerUuid, BlockKey pos) throws IOException {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        Objects.requireNonNull(pos, "pos");
        UUID existingId = byBlock.get(pos);
        if (existingId != null) {
            JukeboxInstance existing = byId.get(existingId);
            if (existing != null && existing.state() == State.PLACED) {
                return existing;
            }
        }
        JukeboxInstance created = new JukeboxInstance(
                UUID.randomUUID(),
                ownerUuid,
                State.PLACED,
                1L,
                newNonce(),
                pos.worldUuid(),
                pos.x(),
                pos.y(),
                pos.z(),
                "",
                "",
                0,
                0L,
                false,
                System.currentTimeMillis()
        );
        putAndPersist(created);
        return created;
    }

    public synchronized TransitionResult createCarried(UUID ownerUuid) throws IOException {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        if (findCarriedByOwner(ownerUuid).isPresent()) {
            return TransitionResult.fail("already_carrying");
        }
        JukeboxInstance created = new JukeboxInstance(
                UUID.randomUUID(),
                ownerUuid,
                State.CARRIED,
                1L,
                newNonce(),
                null,
                0,
                0,
                0,
                "",
                "",
                0,
                0L,
                false,
                System.currentTimeMillis()
        );
        putAndPersist(created);
        return TransitionResult.success(created);
    }

    public synchronized TransitionResult transitionPlacedToCarried(
            UUID instanceId,
            UUID actorUuid,
            boolean isAdmin
    ) throws IOException {
        JukeboxInstance current = byId.get(instanceId);
        if (current == null) {
            return TransitionResult.fail("not_found");
        }
        if (!canModify(current, actorUuid, isAdmin)) {
            return TransitionResult.fail("not_owner");
        }
        if (current.state() != State.PLACED) {
            return TransitionResult.fail("invalid_state:" + current.state());
        }
        Optional<JukeboxInstance> alreadyCarried = findCarriedByOwner(actorUuid);
        if (alreadyCarried.isPresent() && !alreadyCarried.get().instanceId().equals(instanceId)) {
            return TransitionResult.fail("already_carrying");
        }
        BlockKey oldPos = current.blockKey();
        JukeboxInstance next = new JukeboxInstance(
                current.instanceId(),
                current.ownerUuid(),
                State.CARRIED,
                current.version() + 1L,
                newNonce(),
                null,
                0,
                0,
                0,
                current.activeTrackId(),
                current.activeAlbumId(),
                current.albumIndex(),
                current.positionMs(),
                current.paused(),
                System.currentTimeMillis()
        );
        if (oldPos != null) {
            byBlock.remove(oldPos, current.instanceId());
        }
        putAndPersist(next);
        return TransitionResult.success(next);
    }

    public synchronized TransitionResult transitionCarriedToPlaced(
            UUID instanceId,
            UUID actorUuid,
            boolean isAdmin,
            BlockKey targetPos
    ) throws IOException {
        Objects.requireNonNull(targetPos, "targetPos");
        JukeboxInstance current = byId.get(instanceId);
        if (current == null) {
            return TransitionResult.fail("not_found");
        }
        if (!canModify(current, actorUuid, isAdmin)) {
            return TransitionResult.fail("not_owner");
        }
        if (current.state() != State.CARRIED) {
            return TransitionResult.fail("invalid_state:" + current.state());
        }
        UUID occupant = byBlock.get(targetPos);
        if (occupant != null && !occupant.equals(instanceId)) {
            return TransitionResult.fail("block_occupied");
        }
        JukeboxInstance next = new JukeboxInstance(
                current.instanceId(),
                current.ownerUuid(),
                State.PLACED,
                current.version() + 1L,
                newNonce(),
                targetPos.worldUuid(),
                targetPos.x(),
                targetPos.y(),
                targetPos.z(),
                current.activeTrackId(),
                current.activeAlbumId(),
                current.albumIndex(),
                current.positionMs(),
                current.paused(),
                System.currentTimeMillis()
        );
        putAndPersist(next);
        return TransitionResult.success(next);
    }

    /**
     * Idempotently moves an instance into the owner's RECOVERY inbox (death/logout/crash/shutdown).
     * Calling repeatedly for keepInventory=true/false or duplicate events never duplicates the instance.
     */
    public synchronized TransitionResult transitionToRecovery(UUID instanceId) throws IOException {
        JukeboxInstance current = byId.get(instanceId);
        if (current == null) {
            return TransitionResult.fail("not_found");
        }
        if (current.state() == State.RECOVERY) {
            return TransitionResult.idempotent(current);
        }
        if (current.state() == State.CONSUMED) {
            return TransitionResult.fail("already_consumed");
        }
        BlockKey oldPos = current.blockKey();
        JukeboxInstance next = new JukeboxInstance(
                current.instanceId(),
                current.ownerUuid(),
                State.RECOVERY,
                current.version() + 1L,
                newNonce(),
                null,
                0,
                0,
                0,
                current.activeTrackId(),
                current.activeAlbumId(),
                current.albumIndex(),
                current.positionMs(),
                true,
                System.currentTimeMillis()
        );
        if (oldPos != null) {
            byBlock.remove(oldPos, current.instanceId());
        }
        putAndPersist(next);
        return TransitionResult.success(next);
    }

    /**
     * Claims one RECOVERY instance back to CARRIED (bumps version + nonce so any old item copy is invalid).
     */
    public synchronized TransitionResult claimRecoveryToCarried(UUID instanceId, UUID actorUuid, boolean isAdmin)
            throws IOException {
        JukeboxInstance current = byId.get(instanceId);
        if (current == null) {
            return TransitionResult.fail("not_found");
        }
        if (!canModify(current, actorUuid, isAdmin)) {
            return TransitionResult.fail("not_owner");
        }
        if (current.state() != State.RECOVERY) {
            return TransitionResult.fail("invalid_state:" + current.state());
        }
        if (findCarriedByOwner(current.ownerUuid()).isPresent()) {
            return TransitionResult.fail("already_carrying");
        }
        JukeboxInstance next = new JukeboxInstance(
                current.instanceId(),
                current.ownerUuid(),
                State.CARRIED,
                current.version() + 1L,
                newNonce(),
                null,
                0,
                0,
                0,
                current.activeTrackId(),
                current.activeAlbumId(),
                current.albumIndex(),
                current.positionMs(),
                current.paused(),
                System.currentTimeMillis()
        );
        putAndPersist(next);
        return TransitionResult.success(next);
    }

    public synchronized TransitionResult consumeInstance(UUID instanceId, UUID actorUuid, boolean isAdmin)
            throws IOException {
        JukeboxInstance current = byId.get(instanceId);
        if (current == null) {
            return TransitionResult.fail("not_found");
        }
        if (!canModify(current, actorUuid, isAdmin)) {
            return TransitionResult.fail("not_owner");
        }
        if (current.state() == State.CONSUMED) {
            return TransitionResult.idempotent(current);
        }
        BlockKey oldPos = current.blockKey();
        JukeboxInstance next = new JukeboxInstance(
                current.instanceId(),
                current.ownerUuid(),
                State.CONSUMED,
                current.version() + 1L,
                newNonce(),
                null,
                0,
                0,
                0,
                "",
                "",
                0,
                0L,
                false,
                System.currentTimeMillis()
        );
        if (oldPos != null) {
            byBlock.remove(oldPos, current.instanceId());
        }
        putAndPersist(next);
        return TransitionResult.success(next);
    }

    /**
     * Validates whether a PDC-tagged ItemStack is the single authoritative CARRIED copy for holderUuid.
     * Rejects creative clones, stale versions, wrong nonces, or non-CARRIED instances (JB-02).
     */
    public synchronized boolean isAuthoritativeCarriedCopy(
            UUID instanceId,
            long itemVersion,
            String itemNonce,
            UUID holderUuid
    ) {
        if (instanceId == null || itemNonce == null || holderUuid == null) {
            return false;
        }
        JukeboxInstance inst = byId.get(instanceId);
        if (inst == null) {
            return false;
        }
        return inst.state() == State.CARRIED
                && inst.ownerUuid().equals(holderUuid)
                && inst.version() == itemVersion
                && inst.nonce().equals(itemNonce);
    }

    public synchronized void updatePlaybackSnapshot(
            UUID instanceId,
            String activeTrackId,
            String activeAlbumId,
            int albumIndex,
            long positionMs,
            boolean paused
    ) throws IOException {
        JukeboxInstance current = byId.get(instanceId);
        if (current == null || current.state() == State.CONSUMED) {
            return;
        }
        JukeboxInstance updated = new JukeboxInstance(
                current.instanceId(),
                current.ownerUuid(),
                current.state(),
                current.version(),
                current.nonce(),
                current.worldUuid(),
                current.blockX(),
                current.blockY(),
                current.blockZ(),
                activeTrackId,
                activeAlbumId,
                albumIndex,
                positionMs,
                paused,
                System.currentTimeMillis()
        );
        putAndPersist(updated);
    }

    /**
     * Counts how many live (non-CONSUMED) records exist for a given instanceId (invariant: 0 or 1).
     */
    public synchronized int countLiveInstances(UUID instanceId) {
        JukeboxInstance inst = byId.get(instanceId);
        return (inst != null && inst.state() != State.CONSUMED) ? 1 : 0;
    }

    private void putAndPersist(JukeboxInstance inst) throws IOException {
        JukeboxInstance previous = byId.put(inst.instanceId(), inst);
        if (inst.state() == State.PLACED && inst.worldUuid() != null) {
            byBlock.put(inst.blockKey(), inst.instanceId());
        }
        try {
            saveAll();
        } catch (IOException ex) {
            // Roll back in-memory mutation if crash-atomic write failed
            if (previous == null) {
                byId.remove(inst.instanceId());
                if (inst.blockKey() != null) {
                    byBlock.remove(inst.blockKey(), inst.instanceId());
                }
            } else {
                byId.put(previous.instanceId(), previous);
                if (inst.blockKey() != null) {
                    byBlock.remove(inst.blockKey(), inst.instanceId());
                }
                if (previous.state() == State.PLACED && previous.blockKey() != null) {
                    byBlock.put(previous.blockKey(), previous.instanceId());
                }
            }
            throw ex;
        }
    }

    private void saveAll() throws IOException {
        List<Map<String, Object>> records = new ArrayList<>(byId.size());
        for (JukeboxInstance inst : byId.values()) {
            records.add(toMap(inst));
        }
        AtomicFileStore.writeNdjsonAtomic(storageFile, records);
    }

    private static Map<String, Object> toMap(JukeboxInstance inst) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("instanceId", inst.instanceId().toString());
        m.put("ownerUuid", inst.ownerUuid().toString());
        m.put("state", inst.state().name());
        m.put("version", inst.version());
        m.put("nonce", inst.nonce());
        m.put("worldUuid", inst.worldUuid() == null ? "" : inst.worldUuid().toString());
        m.put("blockX", inst.blockX());
        m.put("blockY", inst.blockY());
        m.put("blockZ", inst.blockZ());
        m.put("activeTrackId", inst.activeTrackId());
        m.put("activeAlbumId", inst.activeAlbumId());
        m.put("albumIndex", inst.albumIndex());
        m.put("positionMs", inst.positionMs());
        m.put("paused", inst.paused());
        m.put("updatedAtMs", inst.updatedAtMs());
        return m;
    }

    private static JukeboxInstance fromMap(Map<String, Object> m) {
        UUID instanceId = UUID.fromString(StrictJson.requireString(m, "instanceId"));
        UUID ownerUuid = UUID.fromString(StrictJson.requireString(m, "ownerUuid"));
        State state = State.valueOf(StrictJson.requireString(m, "state"));
        long version = StrictJson.requireLong(m, "version");
        String nonce = StrictJson.optString(m, "nonce", "");
        String rawWorld = StrictJson.optString(m, "worldUuid", "");
        UUID worldUuid = rawWorld.isEmpty() ? null : UUID.fromString(rawWorld);
        int bx = StrictJson.requireInt(m, "blockX");
        int by = StrictJson.requireInt(m, "blockY");
        int bz = StrictJson.requireInt(m, "blockZ");
        String trackId = StrictJson.optString(m, "activeTrackId", "");
        String albumId = StrictJson.optString(m, "activeAlbumId", "");
        int albumIndex = StrictJson.requireInt(m, "albumIndex");
        long posMs = StrictJson.requireLong(m, "positionMs");
        boolean paused = StrictJson.requireBoolean(m, "paused");
        long updatedAtMs = StrictJson.requireLong(m, "updatedAtMs");
        return new JukeboxInstance(
                instanceId, ownerUuid, state, version, nonce,
                worldUuid, bx, by, bz, trackId, albumId, albumIndex, posMs, paused, updatedAtMs
        );
    }

    private static String newNonce() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
