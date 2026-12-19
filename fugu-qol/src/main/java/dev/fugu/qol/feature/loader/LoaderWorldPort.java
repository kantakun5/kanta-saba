package dev.fugu.qol.feature.loader;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Minimal main-thread world port for Q-22 (§4.3 (3)-(4)).
 *
 * <p>The production adapter wraps Paper calls: {@link #loadChunkAsyncNoTicket} is
 * {@code world.getChunkAtAsync(cx, cz, false)} with no ticket issued first, ticket calls are
 * {@code addPluginChunkTicket}/{@code removePluginChunkTicket} gated by the
 * {@code ChunkActivationGuard} 0↔1 reference transitions, and {@link #readChunkPdc} reads the
 * chunk PDC keys {@code fuguqol:loader_id} / {@code fuguqol:loader_pos} ({@code ChunkBukkitValues}).
 * All methods must be called on the main thread in production.
 */
public interface LoaderWorldPort {

    /** Chunk PDC ownership痕跡; both fields null means neither owned key is present. */
    record ChunkPdc(String loaderId, String loaderPos) {
        public static ChunkPdc empty() {
            return new ChunkPdc(null, null);
        }

        public boolean bothAbsent() {
            return loaderId == null && loaderPos == null;
        }
    }

    boolean isChunkLoaded(UUID worldUuid, int chunkX, int chunkZ);

    boolean isBlockLodestone(UUID worldUuid, int blockX, int blockY, int blockZ);

    /** Returns {@link ChunkPdc#empty()} when the chunk is not loaded or carries neither key. */
    ChunkPdc readChunkPdc(UUID worldUuid, int chunkX, int chunkZ);

    long gameTime(UUID worldUuid);

    /**
     * Ticket-free asynchronous chunk load ({@code gen=false} fixed). The caller starts its 5s
     * deadline immediately before this call and re-verifies everything on completion.
     */
    CompletableFuture<Void> loadChunkAsyncNoTicket(UUID worldUuid, int chunkX, int chunkZ);

    void addPluginChunkTicket(UUID worldUuid, int chunkX, int chunkZ);

    void removePluginChunkTicket(UUID worldUuid, int chunkX, int chunkZ);

    boolean pluginTicketHeld(UUID worldUuid, int chunkX, int chunkZ);

    /** Fail-closed default: nothing loaded, nothing placed, async load fails, no ticket is ever held. */
    static LoaderWorldPort failClosed() {
        return new LoaderWorldPort() {
            @Override
            public boolean isChunkLoaded(UUID worldUuid, int chunkX, int chunkZ) {
                return false;
            }

            @Override
            public boolean isBlockLodestone(UUID worldUuid, int blockX, int blockY, int blockZ) {
                return false;
            }

            @Override
            public ChunkPdc readChunkPdc(UUID worldUuid, int chunkX, int chunkZ) {
                return ChunkPdc.empty();
            }

            @Override
            public long gameTime(UUID worldUuid) {
                return 0L;
            }

            @Override
            public CompletableFuture<Void> loadChunkAsyncNoTicket(UUID worldUuid, int chunkX, int chunkZ) {
                return CompletableFuture.failedFuture(
                        new IllegalStateException("LoaderWorldPort is not available (fail-closed)"));
            }

            @Override
            public void addPluginChunkTicket(UUID worldUuid, int chunkX, int chunkZ) {
                // no-op: fail-closed port never holds a ticket
            }

            @Override
            public void removePluginChunkTicket(UUID worldUuid, int chunkX, int chunkZ) {
                // no-op
            }

            @Override
            public boolean pluginTicketHeld(UUID worldUuid, int chunkX, int chunkZ) {
                return false;
            }
        };
    }
}
