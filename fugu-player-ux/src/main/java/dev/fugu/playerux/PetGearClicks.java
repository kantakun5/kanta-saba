package dev.fugu.playerux;

import java.util.Set;
import org.bukkit.event.inventory.ClickType;

/**
 * Click policy for the 27-slot pet gear view. The top inventory is never left to vanilla, so
 * shift-click, drag, number keys, and the cursor cannot pull chrome or duplicate a gear stack.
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
        BACK_HUB,
        BEHAVIOR,
        SIT,
        BACKPACK,
        TREAT,
        CLOSE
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
            if (click == ClickType.LEFT || click == ClickType.RIGHT) {
                Decision button = buttonDecision(rawSlot);
                if (button != null) {
                    return button;
                }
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

    private static Decision buttonDecision(int rawSlot) {
        return switch (rawSlot) {
            case PetGearMenu.BACK_HUB -> Decision.BACK_HUB;
            case PetGearMenu.BEHAVIOR -> Decision.BEHAVIOR;
            case PetGearMenu.SIT -> Decision.SIT;
            case PetGearMenu.CARRY -> Decision.CARRY;
            case PetGearMenu.BACKPACK -> Decision.BACKPACK;
            case PetGearMenu.TREAT -> Decision.TREAT;
            case PetGearMenu.CLOSE -> Decision.CLOSE;
            default -> null;
        };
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
