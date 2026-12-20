package dev.fugu.companion.fabric.client.hub;

import dev.fugu.companion.client.raid.RaidHudState;
import net.minecraft.client.gui.screens.Screen;

/** Shared lock checks for returning to {@code /menu} (B-237): raid in progress and screen-owned locks. */
public final class HubMenuReturnGuard {
    public static final String RAID_LOCK_REASON = "レイド進行中はメニューへ戻れません";

    /** Implemented by screens that cannot be left while a server-side operation is in flight. */
    public interface LockAwareScreen {
        default boolean fuguCanReturnToMenu() {
            return true;
        }

        default String fuguReturnToMenuLockReason() {
            return "";
        }
    }

    private HubMenuReturnGuard() {}

    public static boolean isRaidLocked() {
        try {
            var snapshot = RaidHudState.get().snapshot();
            return snapshot != null && snapshot.active();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public static String raidLockReason() {
        return RAID_LOCK_REASON;
    }

    public static boolean canLeaveForMenu(Screen screen) {
        if (isRaidLocked()) {
            return false;
        }
        if (screen instanceof LockAwareScreen lockAware) {
            try {
                return lockAware.fuguCanReturnToMenu();
            } catch (RuntimeException ex) {
                return false;
            }
        }
        return true;
    }

    /** Lock reason for display in tooltips; empty string when leaving for the menu is allowed. */
    public static String lockReason(Screen screen) {
        if (isRaidLocked()) {
            return RAID_LOCK_REASON;
        }
        if (screen instanceof LockAwareScreen lockAware) {
            try {
                String reason = lockAware.fuguReturnToMenuLockReason();
                return reason == null ? "" : reason;
            } catch (RuntimeException ex) {
                return "";
            }
        }
        return "";
    }
}
