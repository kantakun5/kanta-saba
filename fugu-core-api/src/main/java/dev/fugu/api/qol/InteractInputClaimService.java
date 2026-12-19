package dev.fugu.api.qol;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Process-shared record of consumed interact inputs (pure Java, thread-safe).
 *
 * <p>A claim is keyed by player, tick, hand and action kind (plus the block position for block
 * interacts, or the entity id for entity interacts). Matching ignores {@code sourcePlugin}: the
 * first consumer in a tick owns the input. Block, air and entity claims are strictly separated -
 * a block claim never satisfies an air query ({@code posOrNull == null}) and vice versa.
 *
 * <p>Entries older than {@link #RETENTION_TICKS} ticks relative to the tick of the current
 * claim/query are pruned on every operation, bounding memory without a background thread.
 *
 * <p>Entity wildcard: {@link #claimEntityInteract(UUID, long, HandKind)} records an interact with
 * an unknown/any entity. It matches {@link #isEntityInteractClaimed(UUID, long, HandKind)} (any
 * entity), {@link #isEntityInteractClaimed(UUID, long, HandKind, UUID)} for every entity id, and
 * the generic {@link #isClaimed(UUID, long, HandKind, InteractActionKind, BlockPosKey)} query with
 * {@code INTERACT_ENTITY} and a {@code null} position. A specific-entity claim matches only the
 * any-entity and that specific-entity queries, not the generic {@code isClaimed} air/block query.
 *
 * <p>Tick regression: if the tick observed by an operation goes backwards relative to the highest
 * tick seen so far ({@code lastTick}), every tracked claim is cleared before the operation
 * proceeds. Stale claims from the previous tick epoch must never false-hit when the tick advances
 * to the same value again.
 */
public final class InteractInputClaimService {

    /** Claims older than this many ticks (strictly greater age) are automatically pruned. */
    public static final long RETENTION_TICKS = 20L;

    private static final InteractInputClaimService SHARED = new InteractInputClaimService();

    private record BlockClaim(
            UUID playerId, long tick, HandKind hand, InteractActionKind action, BlockPosKey pos) {}

    private record AirClaim(UUID playerId, long tick, HandKind hand, InteractActionKind action) {}

    private record EntityClaim(UUID playerId, long tick, HandKind hand, UUID entityId) {}

    private final Set<BlockClaim> blockClaims = ConcurrentHashMap.newKeySet();
    private final Set<AirClaim> airClaims = ConcurrentHashMap.newKeySet();
    /** Entity claims; a {@code null} {@code entityId} is the wildcard (any-entity) claim. */
    private final Set<EntityClaim> entityClaims = ConcurrentHashMap.newKeySet();

    /** Highest tick observed so far; guarded by {@code synchronized} on {@link #pruneOlderThan}. */
    private long lastTick = Long.MIN_VALUE;

    /** Process-shared singleton used by plugin adapters. */
    public static InteractInputClaimService shared() {
        return SHARED;
    }

    /** Independent instance for unit tests. */
    public InteractInputClaimService() {}

    public void claimBlockInteract(
            UUID playerId,
            long tick,
            HandKind hand,
            InteractActionKind action,
            BlockPosKey pos,
            String sourcePlugin) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(hand, "hand");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(pos, "pos");
        pruneOlderThan(tick);
        blockClaims.add(new BlockClaim(playerId, tick, hand, action, pos));
    }

    public void claimAirInteract(
            UUID playerId, long tick, HandKind hand, InteractActionKind action, String sourcePlugin) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(hand, "hand");
        Objects.requireNonNull(action, "action");
        pruneOlderThan(tick);
        airClaims.add(new AirClaim(playerId, tick, hand, action));
    }

    public void claimEntityInteract(
            UUID playerId, long tick, HandKind hand, UUID entityId, String sourcePlugin) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(hand, "hand");
        Objects.requireNonNull(entityId, "entityId");
        pruneOlderThan(tick);
        entityClaims.add(new EntityClaim(playerId, tick, hand, entityId));
    }

    /**
     * Wildcard entity interact claim for callers that do not know (or do not care about) the
     * entity id. Matches every {@code isEntityInteractClaimed} query for this player/tick/hand -
     * both the any-entity overload and the specific-entity overload for any entity id - and the
     * generic {@code isClaimed(playerId, tick, hand, INTERACT_ENTITY, null)} query.
     */
    public void claimEntityInteract(UUID playerId, long tick, HandKind hand) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(hand, "hand");
        pruneOlderThan(tick);
        entityClaims.add(new EntityClaim(playerId, tick, hand, null));
    }

    /**
     * @param posOrNull block position for block interacts, or {@code null} to query an air interact
     *     (or, with {@link InteractActionKind#INTERACT_ENTITY}, a wildcard entity interact recorded
     *     via {@link #claimEntityInteract(UUID, long, HandKind)})
     */
    public boolean isClaimed(
            UUID playerId, long tick, HandKind hand, InteractActionKind action, BlockPosKey posOrNull) {
        if (playerId == null || hand == null || action == null) {
            return false;
        }
        pruneOlderThan(tick);
        if (posOrNull != null) {
            return blockClaims.contains(new BlockClaim(playerId, tick, hand, action, posOrNull));
        }
        if (action == InteractActionKind.INTERACT_ENTITY
                && entityClaims.contains(new EntityClaim(playerId, tick, hand, null))) {
            return true;
        }
        return airClaims.contains(new AirClaim(playerId, tick, hand, action));
    }

    /** Any entity interact by this player in this tick/hand, regardless of the entity. */
    public boolean isEntityInteractClaimed(UUID playerId, long tick, HandKind hand) {
        if (playerId == null || hand == null) {
            return false;
        }
        pruneOlderThan(tick);
        for (EntityClaim claim : entityClaims) {
            if (claim.tick() == tick && claim.hand() == hand && claim.playerId().equals(playerId)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Entity-specific variant of {@link #isEntityInteractClaimed(UUID, long, HandKind)}. A
     * wildcard claim ({@link #claimEntityInteract(UUID, long, HandKind)}) matches every entity id.
     */
    public boolean isEntityInteractClaimed(UUID playerId, long tick, HandKind hand, UUID entityId) {
        if (playerId == null || hand == null || entityId == null) {
            return false;
        }
        pruneOlderThan(tick);
        return entityClaims.contains(new EntityClaim(playerId, tick, hand, entityId))
                || entityClaims.contains(new EntityClaim(playerId, tick, hand, null));
    }

    /** Drops every claim of one player (for example on disconnect). */
    public void clearPlayer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        blockClaims.removeIf(claim -> claim.playerId().equals(playerId));
        airClaims.removeIf(claim -> claim.playerId().equals(playerId));
        entityClaims.removeIf(claim -> claim.playerId().equals(playerId));
    }

    private synchronized void pruneOlderThan(long currentTick) {
        if (currentTick < lastTick) {
            // Tick regression (e.g. a new tick epoch): drop every stale claim so an old-epoch
            // entry can never false-hit when the tick reaches the same value again, and adopt
            // the regressed tick as the new epoch baseline.
            blockClaims.clear();
            airClaims.clear();
            entityClaims.clear();
            lastTick = currentTick;
        } else if (currentTick > lastTick) {
            lastTick = currentTick;
        }
        long threshold =
                currentTick < Long.MIN_VALUE + RETENTION_TICKS
                        ? Long.MIN_VALUE
                        : currentTick - RETENTION_TICKS;
        blockClaims.removeIf(claim -> claim.tick() < threshold);
        airClaims.removeIf(claim -> claim.tick() < threshold);
        entityClaims.removeIf(claim -> claim.tick() < threshold);
    }

    /** Total tracked claims across all kinds; package-private for tests and diagnostics. */
    int trackedClaimCount() {
        return blockClaims.size() + airClaims.size() + entityClaims.size();
    }
}
