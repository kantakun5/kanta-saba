package dev.fugu.companion.fabric.client.quickaction;

/**
 * Pure local guard for the face-to-face quick action (B-239 §3-6).
 * Every condition must hold before an {@code OPEN_REQUEST} may be sent and the
 * vanilla use input consumed; any failure leaves the input untouched.
 */
public final class QuickActionGuard {

    public static final double MAX_DISTANCE_SQR = 25.0;
    public static final long COOLDOWN_MS = 300L;
    public static final String RAID_DIMENSION_PREFIX = "fugu_raid";
    public static final String HUNT_ARENA_DIMENSION = "fugu_hunt_arena";

    public enum Reject {
        NONE,
        NOT_SYNCED,
        COMBAT_MODE,
        RESTRICTED_DIMENSION,
        SCREEN_OPEN,
        SPECTATOR,
        PASSENGER,
        USING_ITEM,
        NOT_SHIFTING,
        MAIN_HAND_NOT_EMPTY,
        HOLDING_PET,
        NO_OTHER_PLAYER_TARGET,
        TOO_FAR,
        COOLDOWN
    }

    public record Inputs(
            boolean combatSynced,
            boolean combatMode,
            String dimensionPath,
            boolean screenOpen,
            boolean spectator,
            boolean passenger,
            boolean usingItem,
            boolean shiftDown,
            boolean mainHandEmpty,
            boolean holdingPet,
            boolean hitOtherPlayer,
            double distanceSqr,
            long nowMs,
            long lastRequestMs) {}

    public record Decision(boolean allowed, Reject reject) {
        static Decision allow() {
            return new Decision(true, Reject.NONE);
        }

        static Decision deny(Reject reject) {
            return new Decision(false, reject);
        }
    }

    private QuickActionGuard() {}

    public static boolean isRestrictedDimension(String dimensionPath) {
        return dimensionPath != null
                && (dimensionPath.startsWith(RAID_DIMENSION_PREFIX)
                        || dimensionPath.equals(HUNT_ARENA_DIMENSION));
    }

    public static Decision decide(Inputs inputs) {
        if (inputs == null || !inputs.combatSynced()) {
            return Decision.deny(Reject.NOT_SYNCED);
        }
        if (inputs.combatMode()) {
            return Decision.deny(Reject.COMBAT_MODE);
        }
        if (inputs.dimensionPath() == null
                || inputs.dimensionPath().isEmpty()
                || isRestrictedDimension(inputs.dimensionPath())) {
            return Decision.deny(Reject.RESTRICTED_DIMENSION);
        }
        if (inputs.screenOpen()) {
            return Decision.deny(Reject.SCREEN_OPEN);
        }
        if (inputs.spectator()) {
            return Decision.deny(Reject.SPECTATOR);
        }
        if (inputs.passenger()) {
            return Decision.deny(Reject.PASSENGER);
        }
        if (inputs.usingItem()) {
            return Decision.deny(Reject.USING_ITEM);
        }
        if (!inputs.shiftDown()) {
            return Decision.deny(Reject.NOT_SHIFTING);
        }
        if (!inputs.mainHandEmpty()) {
            return Decision.deny(Reject.MAIN_HAND_NOT_EMPTY);
        }
        if (inputs.holdingPet()) {
            return Decision.deny(Reject.HOLDING_PET);
        }
        if (!inputs.hitOtherPlayer()) {
            return Decision.deny(Reject.NO_OTHER_PLAYER_TARGET);
        }
        if (!(inputs.distanceSqr() <= MAX_DISTANCE_SQR)) {
            return Decision.deny(Reject.TOO_FAR);
        }
        if (inputs.lastRequestMs() > 0L && inputs.nowMs() - inputs.lastRequestMs() < COOLDOWN_MS) {
            return Decision.deny(Reject.COOLDOWN);
        }
        return Decision.allow();
    }
}
