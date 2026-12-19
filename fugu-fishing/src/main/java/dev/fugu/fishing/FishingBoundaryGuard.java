package dev.fugu.fishing;

import java.util.Locale;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * B-257 (G5-M44-02 / B222-D036): fail-closed raid / protected-world boundary for fishing.
 *
 * <p>Protected worlds mirror the platform defaults used elsewhere ({@code fugu_raid*} raid
 * worlds and {@code fugu_hunt_arena}). A {@code null}/blank/unresolvable world is {@link
 * Verdict#UNKNOWN} and callers must reject new mutations (fail-closed); only {@link
 * Verdict#ALLOWED} may proceed. Evaluation always uses the player's <em>current</em> world at
 * call time, never a world captured when a screen was opened.
 */
public final class FishingBoundaryGuard {
    public static final String RAID_WORLD_PREFIX = "fugu_raid";
    public static final String PROTECTED_WORLD = "fugu_hunt_arena";

    public static final String MESSAGE_FORBIDDEN = "レイド・保護区域では釣り機能は使用できません";
    public static final String MESSAGE_UNKNOWN = "現在のワールドを確認できないため操作できません";

    public enum Verdict {
        ALLOWED,
        FORBIDDEN,
        UNKNOWN
    }

    private FishingBoundaryGuard() {}

    public static Verdict evaluateWorldName(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return Verdict.UNKNOWN;
        }
        String norm = worldName.trim().toLowerCase(Locale.ROOT);
        if (norm.startsWith(RAID_WORLD_PREFIX) || norm.equals(PROTECTED_WORLD)) {
            return Verdict.FORBIDDEN;
        }
        return Verdict.ALLOWED;
    }

    public static Verdict evaluate(World world) {
        return world == null ? Verdict.UNKNOWN : evaluateWorldName(world.getName());
    }

    public static Verdict evaluate(Location location) {
        return location == null ? Verdict.UNKNOWN : evaluate(location.getWorld());
    }

    public static Verdict evaluate(Player player) {
        if (player == null || !player.isOnline()) {
            return Verdict.UNKNOWN;
        }
        try {
            return evaluate(player.getWorld());
        } catch (RuntimeException | LinkageError ex) {
            return Verdict.UNKNOWN;
        }
    }

    /** Current-world verdict for asynchronous re-checks; any resolution failure is UNKNOWN. */
    public static Verdict evaluateById(UUID playerId) {
        if (playerId == null) {
            return Verdict.UNKNOWN;
        }
        try {
            Player player = Bukkit.getPlayer(playerId);
            return evaluate(player);
        } catch (RuntimeException | LinkageError ex) {
            return Verdict.UNKNOWN;
        }
    }

    public static boolean isAllowed(Verdict verdict) {
        return verdict == Verdict.ALLOWED;
    }

    public static String messageFor(Verdict verdict) {
        return verdict == Verdict.FORBIDDEN ? MESSAGE_FORBIDDEN : MESSAGE_UNKNOWN;
    }

    static Verdict orUnknown(Verdict verdict) {
        return verdict == null ? Verdict.UNKNOWN : verdict;
    }

    static boolean sameWorldAllowed(String worldName) {
        return isAllowed(evaluateWorldName(worldName));
    }
}
