package dev.fugu.playerux.onboarding;

import java.util.Optional;

/**
 * Pure server-side face-to-face validation decision (B-239 design §3-6). The Bukkit bridge
 * samples every fact on the main thread and calls {@link #decide}; unit tests drive each
 * rejection branch without a server.
 *
 * <p>Priority: identity/visibility problems are {@code UNAVAILABLE} (never leak hidden
 * targets: vanished, NPC, self, spectator, different world, unresolved entity), then
 * {@code RESTRICTED} worlds, then fail-closed {@code COMBAT}, then riding/dead {@code BLOCKED},
 * then {@code TOO_FAR} (&gt;5.0m), then line-of-sight / view-angle {@code BLOCKED}.
 */
public final class QuickActionValidator {

    public static final double MAX_DISTANCE = 5.0d;
    public static final double MAX_DISTANCE_SQ = MAX_DISTANCE * MAX_DISTANCE;

    /** cos(45deg): the server re-checks that the actor really faces the target. */
    public static final double MIN_VIEW_DOT = 0.70710678d;

    private QuickActionValidator() {}

    public record Input(
            boolean targetResolved,
            boolean targetIsSelf,
            boolean actorSpectator,
            boolean targetSpectator,
            boolean actorCanSeeTarget,
            boolean targetHasNpcMetadata,
            boolean sameWorld,
            boolean restrictedWorld,
            boolean combatSpiAvailable,
            boolean combatQueryFailed,
            boolean actorInCombatMode,
            boolean actorInCombat,
            boolean targetInCombatMode,
            boolean targetInCombat,
            boolean actorRiding,
            boolean targetRiding,
            boolean actorDead,
            boolean targetDead,
            double distanceSquared,
            boolean lineOfSightBlocked,
            double viewDot) {}

    /** Empty = allowed; otherwise the RESULT code to send back. */
    public static Optional<QuickActionWireCodec.ResultCode> decide(Input in) {
        if (in == null || !in.targetResolved()) {
            return Optional.of(QuickActionWireCodec.ResultCode.UNAVAILABLE);
        }
        if (in.targetIsSelf()
                || in.actorSpectator()
                || in.targetSpectator()
                || !in.actorCanSeeTarget()
                || in.targetHasNpcMetadata()
                || !in.sameWorld()) {
            return Optional.of(QuickActionWireCodec.ResultCode.UNAVAILABLE);
        }
        if (in.restrictedWorld()) {
            return Optional.of(QuickActionWireCodec.ResultCode.RESTRICTED);
        }
        // Fail-closed: an unavailable SPI or any failed/thrown combat query refuses as COMBAT
        // (patrol A2 P2-2: a query exception must never read as "not in combat").
        if (!in.combatSpiAvailable()
                || in.combatQueryFailed()
                || in.actorInCombatMode()
                || in.actorInCombat()
                || in.targetInCombatMode()
                || in.targetInCombat()) {
            return Optional.of(QuickActionWireCodec.ResultCode.COMBAT);
        }
        if (in.actorRiding() || in.targetRiding() || in.actorDead() || in.targetDead()) {
            return Optional.of(QuickActionWireCodec.ResultCode.BLOCKED);
        }
        if (!(in.distanceSquared() <= MAX_DISTANCE_SQ)) {
            return Optional.of(QuickActionWireCodec.ResultCode.TOO_FAR);
        }
        // !(>=) so a NaN view dot also fails closed.
        if (in.lineOfSightBlocked() || !(in.viewDot() >= MIN_VIEW_DOT)) {
            return Optional.of(QuickActionWireCodec.ResultCode.BLOCKED);
        }
        return Optional.empty();
    }

    /** Restricted worlds: {@code fugu_raid*} prefixes and {@code fugu_hunt_arena}. */
    public static boolean isRestrictedWorldName(String worldName) {
        if (worldName == null) {
            return false;
        }
        return worldName.startsWith("fugu_raid") || worldName.equals("fugu_hunt_arena");
    }

    /**
     * Fixed server command table (design §3-6). The action enum is mapped server-side and the
     * target name always comes from the server-stored session target — never from the client.
     * Action 3 (PAY) has no integrated /pay entrance in B-239 and is always refused.
     */
    public static Optional<String> commandFor(int action, String serverTargetName) {
        if (serverTargetName == null || serverTargetName.isBlank()) {
            return Optional.empty();
        }
        return switch (action) {
            case QuickActionWireCodec.ACTION_CHINCHIRO ->
                    Optional.of("/chinchiro " + serverTargetName);
            case QuickActionWireCodec.ACTION_COINTOSS ->
                    Optional.of("/cointoss " + serverTargetName);
            case QuickActionWireCodec.ACTION_TRADE ->
                    Optional.of("/trade " + serverTargetName);
            case QuickActionWireCodec.ACTION_PARTY_INVITE ->
                    Optional.of("/party invite " + serverTargetName);
            default -> Optional.empty();
        };
    }

    /**
     * Capabilities bitmask from actual command presence. Pay (bit 3) is always false in B-239
     * because the B-215 /pay entrance is not integrated on main.
     */
    public static int capabilities(boolean chinchiroPresent, boolean cointossPresent,
            boolean tradePresent, boolean partyPresent) {
        int mask = 0;
        if (chinchiroPresent) {
            mask |= QuickActionWireCodec.CAP_CHINCHIRO;
        }
        if (cointossPresent) {
            mask |= QuickActionWireCodec.CAP_COINTOSS;
        }
        if (tradePresent) {
            mask |= QuickActionWireCodec.CAP_TRADE;
        }
        // CAP_PAY intentionally never set in B-239.
        if (partyPresent) {
            mask |= QuickActionWireCodec.CAP_PARTY_INVITE;
        }
        return mask;
    }
}
