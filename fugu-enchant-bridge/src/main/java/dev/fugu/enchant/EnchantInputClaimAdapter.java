package dev.fugu.enchant;

import dev.fugu.api.qol.HandKind;
import dev.fugu.api.qol.BlockPosKey;
import dev.fugu.api.qol.InteractActionKind;
import dev.fugu.api.qol.InteractInputClaimService;
import java.util.UUID;

/**
 * Lazy-isolation adapter over the pure-Java {@link InteractInputClaimService} (B-243a section
 * 2.1). Listener bodies never reference {@code dev.fugu.api.qol.*} types directly: they call
 * these primitive-signature methods and additionally guard the call site with {@code catch
 * (LinkageError | RuntimeException)}.
 *
 * <p>Queries ({@code is*Claimed}) are fail-closed: a {@code LinkageError} propagates to the
 * caller (which must block the action), and any other runtime failure reports {@code true}
 * (claimed/blocked). Only the recording methods ({@code claim*}/{@code clearPlayer}) swallow
 * failures best-effort, because losing history must never break the recording listener itself.
 */
public final class EnchantInputClaimAdapter {
    private EnchantInputClaimAdapter() {}

    /** Fail-closed query: LinkageError propagates; runtime failures report claimed (true). */
    public static boolean isRightClickAirClaimed(UUID playerId, long tick) {
        try {
            return InteractInputClaimService.shared()
                    .isClaimed(
                            playerId,
                            tick,
                            HandKind.MAIN_HAND,
                            InteractActionKind.RIGHT_CLICK_AIR,
                            null);
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** Fail-closed query: LinkageError propagates; runtime failures report claimed (true). */
    public static boolean isRightClickBlockClaimed(
            UUID playerId, long tick, UUID worldId, int x, int y, int z) {
        if (worldId == null) {
            return true;
        }
        try {
            return InteractInputClaimService.shared()
                    .isClaimed(
                            playerId,
                            tick,
                            HandKind.MAIN_HAND,
                            InteractActionKind.RIGHT_CLICK_BLOCK,
                            new BlockPosKey(worldId, x, y, z));
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** Fail-closed query: LinkageError propagates; runtime failures report claimed (true). */
    public static boolean isEntityInteractClaimed(UUID playerId, long tick) {
        try {
            return InteractInputClaimService.shared()
                    .isEntityInteractClaimed(playerId, tick, HandKind.MAIN_HAND);
        } catch (RuntimeException e) {
            return true;
        }
    }

    public static void claimRightClickAir(UUID playerId, long tick, String sourcePlugin) {
        try {
            InteractInputClaimService.shared()
                    .claimAirInteract(
                            playerId, tick, HandKind.MAIN_HAND, InteractActionKind.RIGHT_CLICK_AIR,
                            sourcePlugin);
        } catch (LinkageError | RuntimeException ignored) {
            // core-api unavailable: recording is best-effort history only
        }
    }

    public static void claimRightClickBlock(
            UUID playerId, long tick, UUID worldId, int x, int y, int z, String sourcePlugin) {
        try {
            if (worldId == null) {
                return;
            }
            InteractInputClaimService.shared()
                    .claimBlockInteract(
                            playerId,
                            tick,
                            HandKind.MAIN_HAND,
                            InteractActionKind.RIGHT_CLICK_BLOCK,
                            new BlockPosKey(worldId, x, y, z),
                            sourcePlugin);
        } catch (LinkageError | RuntimeException ignored) {
            // core-api unavailable: recording is best-effort history only
        }
    }

    public static void claimEntityInteract(UUID playerId, long tick, String sourcePlugin) {
        try {
            InteractInputClaimService.shared()
                    .claimEntityInteract(playerId, tick, HandKind.MAIN_HAND);
        } catch (LinkageError | RuntimeException ignored) {
            // core-api unavailable: recording is best-effort history only
        }
    }

    public static void clearPlayer(UUID playerId) {
        try {
            InteractInputClaimService.shared().clearPlayer(playerId);
        } catch (LinkageError | RuntimeException ignored) {
            // core-api unavailable: nothing to clear
        }
    }
}
