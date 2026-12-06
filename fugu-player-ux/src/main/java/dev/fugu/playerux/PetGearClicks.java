package dev.fugu.playerux;

import java.util.Set;
import org.bukkit.event.inventory.ClickType;

/**
 * Click policy for the pet gear view. The top inventory is never left to vanilla, so shift-click,
 * drag, number keys, and the cursor cannot pull chrome or duplicate a gear stack.
 */
public final class PetGearClicks {
    public enum Decision {
        CANCEL,
        VANILLA,
        GEAR_CURSOR,
        SHIFT_INTO,
        SHIFT_OUT,
        HOTBAR,
        DROP_SLOT,
        CARRY,
        UPGRADE,
        PICKUP_TOGGLE
    }

    private PetGearClicks() {}

    public static Decision decide(ClickType click, int rawSlot, int topSize) {
        if (click == null || click == ClickType.DOUBLE_CLICK || click == ClickType.MIDDLE || click == ClickType.UNKNOWN) {
            return Decision.CANCEL;
        }
        if (click == ClickType.WINDOW_BORDER_LEFT || click == ClickType.WINDOW_BORDER_RIGHT) {
            if (rawSlot >= 0 && rawSlot < topSize) {
                return Decision.CANCEL;
            }
            return Decision.VANILLA;
        }
        if (rawSlot < 0) {
            if (click == ClickType.DROP || click == ClickType.CONTROL_DROP) {
                return Decision.VANILLA;
            }
            return Decision.CANCEL;
        }
        if (rawSlot < topSize) {
            if (rawSlot == PetGearMenu.CARRY && (click == ClickType.LEFT || click == ClickType.RIGHT)) {
                return Decision.CARRY;
            }
            if (rawSlot == PetGearMenu.UPGRADE && (click == ClickType.LEFT || click == ClickType.RIGHT)) {
                return Decision.UPGRADE;
            }
            if (rawSlot == PetGearMenu.PICKUP_TOGGLE && (click == ClickType.LEFT || click == ClickType.RIGHT)) {
                return Decision.PICKUP_TOGGLE;
            }
            if (PetGearMenu.isGearRaw(rawSlot)) {
                if (click == ClickType.LEFT || click == ClickType.RIGHT || click == ClickType.CREATIVE) {
                    return Decision.GEAR_CURSOR;
                }
                if (click == ClickType.SHIFT_LEFT || click == ClickType.SHIFT_RIGHT) {
                    return Decision.SHIFT_OUT;
                }
                if (click == ClickType.NUMBER_KEY) {
                    return Decision.HOTBAR;
                }
                if (click == ClickType.DROP || click == ClickType.CONTROL_DROP) {
                    return Decision.DROP_SLOT;
                }
            }
            return Decision.CANCEL;
        }
        if (click == ClickType.SHIFT_LEFT || click == ClickType.SHIFT_RIGHT) {
            return Decision.SHIFT_INTO;
        }
        return Decision.VANILLA;
    }

    public static boolean dragHitsTop(Set<Integer> rawSlots, int topSize) {
        if (rawSlots == null) {
            return false;
        }
        for (int raw : rawSlots) {
            if (raw >= 0 && raw < topSize) {
                return true;
            }
        }
        return false;
    }
}
