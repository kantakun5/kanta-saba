package dev.fugu.qol.feature.concrete.frames;

import java.util.Locale;
import java.util.Set;

/** Pure Q-11 toggle / auto-show predicates (§3.1 Q-11, §4.5). No Bukkit calls. */
public final class InvisibleFrameLogic {

    public static final String HIDDEN_FRAME_KEY = "fuguqol:hidden_frame";
    public static final String FRAME_OP_GEN_KEY = "fuguqol:frame_op_gen";
    public static final String MANAGED_BOARD_KEY = "fugumarket:board_entity_id";
    public static final String SYSTEM_NON_PLAYER = "SYSTEM_NON_PLAYER";

    private InvisibleFrameLogic() {}

    public enum ToggleReject {
        NOT_SNEAKING,
        NOT_MAIN_HAND,
        NOT_SHEARS,
        MANAGED_FRAME,
        UNBREAKABLE_HELD,
        NO_ITEM_INSIDE_TO_HIDE,
        NOT_A_FRAME
    }

    public record ToggleInput(
            boolean sneaking,
            boolean mainHand,
            String heldMaterial,
            boolean managedPdcPresent,
            boolean heldUnbreakable,
            boolean frameIsItemFrameOrGlow,
            boolean hasItemInside,
            boolean currentlyVisible) {}

    public static boolean isShears(String material) {
        if (material == null) {
            return false;
        }
        String s = material.trim().toUpperCase(Locale.ROOT);
        int colon = s.lastIndexOf(':');
        if (colon >= 0 && colon + 1 < s.length()) {
            s = s.substring(colon + 1);
        }
        return s.equals("SHEARS");
    }

    public static ToggleReject rejectReason(ToggleInput in) {
        if (in == null) {
            return ToggleReject.NOT_A_FRAME;
        }
        if (!in.frameIsItemFrameOrGlow()) {
            return ToggleReject.NOT_A_FRAME;
        }
        if (!in.sneaking()) {
            return ToggleReject.NOT_SNEAKING;
        }
        if (!in.mainHand()) {
            return ToggleReject.NOT_MAIN_HAND;
        }
        if (!isShears(in.heldMaterial())) {
            return ToggleReject.NOT_SHEARS;
        }
        if (in.managedPdcPresent()) {
            return ToggleReject.MANAGED_FRAME;
        }
        if (in.heldUnbreakable()) {
            return ToggleReject.UNBREAKABLE_HELD;
        }
        // Hiding requires an item inside; showing (currently invisible) always allowed.
        if (in.currentlyVisible() && !in.hasItemInside()) {
            return ToggleReject.NO_ITEM_INSIDE_TO_HIDE;
        }
        return null;
    }

    public static boolean canToggle(ToggleInput in) {
        return rejectReason(in) == null;
    }

    /** Survival/Adventure consumes 1 durability; Creative consumes nothing. */
    public static boolean consumesDurability(boolean creative) {
        return !creative;
    }

    /**
     * Post-damage outcomes that count as LIVE_APPLIED evidence: the shears remaining amount is
     * {@code 0} (destroyed → AIR), {@code 1} (resized from a stack), or resized lower. Any of
     * {@code 0}/{@code 1}/resized/AIR is accepted, exactly as §3.1 Q-11 specifies.
     */
    public static boolean isAppliedDurabilityOutcome(int beforeAmount, int afterAmount, boolean afterIsAir) {
        if (afterIsAir) {
            return beforeAmount > 0;
        }
        return afterAmount >= 0 && afterAmount < beforeAmount;
    }

    /**
     * Durability evidence including the damage value: a normal (amount=1) shears is NOT resized on
     * damage, so an amount-only check falsely quarantines it. Applied evidence is a damage increase
     * ({@code Damageable#getDamage()}), a destroyed/AIR stack, or an amount decrease. Pass
     * {@code beforeDamage}/{@code afterDamage} as {@code -1} when the meta is not {@code Damageable}.
     */
    public static boolean isAppliedDurabilityOutcome(
            int beforeAmount, int beforeDamage, int afterAmount, int afterDamage, boolean afterIsAir) {
        if (afterIsAir) {
            return beforeAmount > 0;
        }
        if (isAppliedDurabilityOutcome(beforeAmount, afterAmount, false)) {
            return true;
        }
        return beforeDamage >= 0 && afterDamage > beforeDamage;
    }

    // ---- auto-show ----

    public enum AutoShowTrigger {
        PLAYER_ITEM_FRAME_CHANGE_REMOVE,
        NON_PLAYER_ENTITY_DAMAGE
    }

    public record AutoShowInput(
            AutoShowTrigger trigger,
            boolean hiddenMarkerPresent,
            boolean itemInsideAfter,
            boolean frameStillAlive,
            boolean hangingBreakEvent,
            boolean autoShowEnabled) {}

    public static boolean shouldAutoShow(AutoShowInput in) {
        if (in == null || !in.autoShowEnabled()) {
            return false;
        }
        if (in.hangingBreakEvent() || !in.frameStillAlive()) {
            return false;
        }
        if (!in.hiddenMarkerPresent()) {
            return false;
        }
        return !in.itemInsideAfter();
    }

    /** Actor attribution for the auto-show op row. */
    public static String actorFor(AutoShowTrigger trigger, String playerUuid) {
        return trigger == AutoShowTrigger.NON_PLAYER_ENTITY_DAMAGE ? SYSTEM_NON_PLAYER : playerUuid;
    }

    public static final Set<String> MANAGED_PDC_KEYS =
            Set.of(MANAGED_BOARD_KEY, "fuguqol:loader_id");
}
