package dev.fugu.paper.claim;

import dev.fugu.api.delivery.WorldChunkSaveVerifier;
import dev.fugu.contracts.codec.Sha256;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * {@link WorldChunkSaveVerifier} implementation (B-238 design §7.3): proves a container mutation
 * by reading the on-disk region file back, never from live inventory state.
 *
 * <p>Flow: reject unloaded chunks outright; hop to the main thread for {@code world.save()};
 * then, on a dedicated worker, parse {@code region/r.<rx>.<rz>.mca}, locate the target chunk's
 * block entity at {@code chestPos}, fingerprint its {@code Items} slots with {@link
 * CanonicalSlotFingerprint}, and compare the requested slots exactly. Only an exact read-back
 * match yields a {@link SaveProof} whose {@code save_proof_id} binds op/world/chunk/position,
 * the after-image fingerprints, and the region file mtime. Every failure completes with {@link
 * Optional#empty()} so callers keep the operation unpaid/quarantined.
 */
public final class PaperWorldChunkSaveVerifier implements WorldChunkSaveVerifier {

    private static final long MAX_REGION_BYTES = 64L * 1024 * 1024;
    private static final long MAIN_SAVE_TIMEOUT_SECONDS = 10L;

    private final JavaPlugin plugin;
    private final Logger logger;
    private final ExecutorService worker;

    public PaperWorldChunkSaveVerifier(JavaPlugin plugin, Logger logger) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.logger = logger;
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "world-chunk-save-verifier");
            thread.setDaemon(true);
            return thread;
        };
        this.worker = Executors.newSingleThreadExecutor(factory);
    }

    @Override
    public CompletableFuture<Optional<SaveProof>> verifyChunkSaveAsync(ChunkSaveRequest request) {
        Objects.requireNonNull(request, "request");
        try {
            return CompletableFuture.supplyAsync(() -> verifyOnWorker(request), worker);
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
    }

    private Optional<SaveProof> verifyOnWorker(ChunkSaveRequest request) {
        try {
            World world = plugin.getServer().getWorld(request.worldName());
            if (world == null || !world.isChunkLoaded(request.chunkX(), request.chunkZ())) {
                return Optional.empty();
            }
            if (!saveWorldOnMain(world)) {
                return Optional.empty();
            }
            return proveFromDisk(world.getWorldFolder().toPath(), request);
        } catch (RuntimeException ex) {
            if (logger != null) {
                logger.warning("world chunk save verification failed: " + ex.getMessage());
            }
            return Optional.empty();
        }
    }

    private boolean saveWorldOnMain(World world) {
        if (plugin.getServer().isPrimaryThread()) {
            world.save();
            return true;
        }
        CompletableFuture<Void> done = new CompletableFuture<>();
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    world.save();
                    done.complete(null);
                } catch (RuntimeException ex) {
                    done.completeExceptionally(ex);
                }
            });
        } catch (RuntimeException ex) {
            return false;
        }
        try {
            done.get(MAIN_SAVE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * Pure disk read-back (also the unit-test entry point): reads the region file under {@code
     * worldFolder} (or its level root) and proves the requested slots.
     */
    public static Optional<SaveProof> proveFromDisk(Path worldFolder, ChunkSaveRequest request) {
        Objects.requireNonNull(worldFolder, "worldFolder");
        Objects.requireNonNull(request, "request");
        int[] pos = parseChestPos(request.chestPos());
        if (pos == null) {
            return Optional.empty();
        }
        int blockX = pos[0];
        int blockY = pos[1];
        int blockZ = pos[2];
        if ((blockX >> 4) != request.chunkX() || (blockZ >> 4) != request.chunkZ()) {
            return Optional.empty();
        }
        int regionX = Math.floorDiv(request.chunkX(), 32);
        int regionZ = Math.floorDiv(request.chunkZ(), 32);
        String regionName = "r." + regionX + "." + regionZ + ".mca";
        Path region = worldFolder.resolve("region").resolve(regionName);
        if (!Files.isRegularFile(region)) {
            Path levelRoot = PlayerdataPaths.resolveLevelRoot(worldFolder);
            Path alt = levelRoot.resolve("region").resolve(regionName);
            if (Files.isRegularFile(alt)) {
                region = alt;
            } else {
                return Optional.empty();
            }
        }
        try {
            long mtimeMs = Files.getLastModifiedTime(region).toMillis();
            if (Files.size(region) > MAX_REGION_BYTES) {
                return Optional.empty();
            }
            byte[] chunkBytes = readChunkBytes(region, request.chunkX(), request.chunkZ());
            if (chunkBytes == null) {
                return Optional.empty();
            }
            Object root = PlayerdataNbtInspector.parseNbtRoot(chunkBytes);
            if (!(root instanceof Map<?, ?>)) {
                return Optional.empty();
            }
            // A missing block entity is a proof failure, never an all-empty image: without this
            // guard an absent BE would spuriously satisfy an all-empty-slots expectation.
            Optional<Map<Integer, String>> diskFingerprintsOpt = blockEntityFingerprints(
                    PlayerdataNbtInspector.castMap((Map<?, ?>) root), blockX, blockY, blockZ);
            if (diskFingerprintsOpt.isEmpty()) {
                return Optional.empty();
            }
            Map<Integer, String> diskFingerprints = diskFingerprintsOpt.get();
            for (Map.Entry<Integer, String> expected : request.afterSlotFingerprintsBySlot().entrySet()) {
                String disk = diskFingerprints.getOrDefault(
                        expected.getKey(), CanonicalSlotFingerprint.emptyFingerprint(expected.getKey()));
                if (!disk.equals(expected.getValue())) {
                    return Optional.empty();
                }
            }
            String afterString = CanonicalSlotFingerprint.canonicalSlotFingerprintsString(
                    request.afterSlotFingerprintsBySlot());
            String proofId = WorldChunkSaveVerifier.computeSaveProofId(
                    request.opId(), request.worldName(), request.chunkX(), request.chunkZ(),
                    request.chestPos(), afterString, mtimeMs);
            return Optional.of(new SaveProof(
                    proofId, request.opId(), request.worldName(), request.chunkX(),
                    request.chunkZ(), request.chestPos(), mtimeMs, Sha256.hexOfUtf8(afterString)));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    /**
     * Slot fingerprints of the block entity at the given position. Returns {@link Optional#empty()}
     * when no block entity exists at that position on disk (proof failure — an absent BE must
     * never be reported as an empty-slot image); a present BE with no items yields a present,
     * empty map.
     */
    static Optional<Map<Integer, String>> blockEntityFingerprints(
            Map<String, Object> chunkRoot, int blockX, int blockY, int blockZ) {
        Object entities = chunkRoot.get("block_entities");
        if (!(entities instanceof List<?> list)) {
            return Optional.empty();
        }
        for (Object element : list) {
            if (!(element instanceof Map<?, ?>)) {
                continue;
            }
            Map<String, Object> entity = PlayerdataNbtInspector.castMap((Map<?, ?>) element);
            int x = PlayerdataNbtInspector.scalarInt(entity.get("x"), Integer.MIN_VALUE);
            int y = PlayerdataNbtInspector.scalarInt(entity.get("y"), Integer.MIN_VALUE);
            int z = PlayerdataNbtInspector.scalarInt(entity.get("z"), Integer.MIN_VALUE);
            if (x != blockX || y != blockY || z != blockZ) {
                continue;
            }
            Map<Integer, String> out = new LinkedHashMap<>();
            Object items = entity.get("Items");
            if (items instanceof List<?> itemList) {
                int index = 0;
                for (Object itemObj : itemList) {
                    if (!(itemObj instanceof Map<?, ?>)) {
                        index++;
                        continue;
                    }
                    Map<String, Object> item = PlayerdataNbtInspector.castMap((Map<?, ?>) itemObj);
                    int slot = PlayerdataNbtInspector.scalarInt(item.get("Slot"), index);
                    var tuple = PlayerdataNbtInspector.tupleFromNbtItem(slot, item);
                    if (!tuple.isEmpty()) {
                        out.put(slot, CanonicalSlotFingerprint.fingerprintHex(tuple));
                    }
                    index++;
                }
            }
            return Optional.of(out);
        }
        return Optional.empty();
    }

    private static byte[] readChunkBytes(Path regionFile, int chunkX, int chunkZ) throws IOException {
        byte[] all = Files.readAllBytes(regionFile);
        int index = (chunkX & 31) + 32 * (chunkZ & 31);
        int headerOffset = index * 4;
        if (all.length < 8192 || headerOffset + 4 > all.length) {
            return null;
        }
        int sectorOffset = readIntBE(all, headerOffset) >> 8;
        int sectorCount = all[headerOffset + 3] & 0xFF;
        if (sectorOffset <= 0 || sectorCount <= 0) {
            return null;
        }
        int start = sectorOffset * 4096;
        if (start + 4 > all.length) {
            return null;
        }
        int length = readIntBE(all, start);
        if (length <= 0 || start + 4 + length > all.length) {
            return null;
        }
        int compression = all[start + 4] & 0xFF;
        byte[] compressed = new byte[length - 1];
        System.arraycopy(all, start + 5, compressed, 0, compressed.length);
        return PlayerdataNbtInspector.inflateBounded(compressed, compression, 16L * 1024 * 1024);
    }

    private static int readIntBE(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24)
                | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8)
                | (bytes[offset + 3] & 0xFF);
    }

    private static int[] parseChestPos(String chestPos) {
        String[] parts = chestPos.split(",", -1);
        if (parts.length != 3) {
            return null;
        }
        try {
            return new int[] {
                Integer.parseInt(parts[0].trim()),
                Integer.parseInt(parts[1].trim()),
                Integer.parseInt(parts[2].trim())
            };
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public void close() {
        worker.shutdownNow();
    }
}
