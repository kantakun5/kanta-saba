package dev.fugu.playerux;

import java.util.Locale;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Fail-closed protected-world guard shared by pet, RTP and mirror movement (B-257).
 *
 * <p>The pure name check treats unknown (null/blank) worlds as protected. The player check also
 * honours a customised {@code FuguRaid} world name and active raid participation; any failure to
 * confirm the boundary blocks the operation instead of allowing it.
 */
public final class BoundaryWorldGuard {
    public static final String RAID_WORLD_PREFIX = "fugu_raid";
    public static final String HUNT_ARENA_WORLD = "fugu_hunt_arena";

    public static final String RTP_DENIED = "レイド／コロシアム中は RTP できません";
    public static final String MIRROR_DENIED = "レイド／コロシアム中は魔法の鏡を使えません";
    public static final String PET_CALL_DENIED = "レイド／コロシアム中はペットを呼び寄せできません";
    public static final String PET_REVIVE_DENIED = "レイド／コロシアム中はペットを蘇生できません";
    public static final String BOUNDARY_DENIED = "レイド／コロシアム中はこの操作は使えません";

    private BoundaryWorldGuard() {}

    /** Pure name check: raid worlds (prefix) and the hunt arena; unknown worlds are protected. */
    public static boolean isProtectedWorldName(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return true;
        }
        String normalized = worldName.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith(RAID_WORLD_PREFIX) || normalized.equals(HUNT_ARENA_WORLD);
    }

    public static String worldNameOf(Player player) {
        if (player == null) {
            return null;
        }
        try {
            return player.getWorld() == null ? null : player.getWorld().getName();
        } catch (Throwable ex) {
            return null;
        }
    }

    /** True when the player is in a protected world / active raid, or the boundary is unknown. */
    public static boolean isBoundaryBlocked(Player player) {
        if (player == null) {
            return true;
        }
        String worldName = worldNameOf(player);
        if (isProtectedWorldName(worldName)) {
            return true;
        }
        Plugin raidPlugin;
        try {
            var pluginManager = Bukkit.getPluginManager();
            raidPlugin = pluginManager == null ? null : pluginManager.getPlugin("FuguRaid");
        } catch (Throwable ex) {
            return true;
        }
        if (raidPlugin == null || !raidPlugin.isEnabled()) {
            return false;
        }
        try {
            var config = raidPlugin.getConfig();
            String configured = config == null ? null : config.getString("raid.world", "fugu_raid");
            if (configured != null
                    && !configured.isBlank()
                    && worldName != null
                    && configured.equalsIgnoreCase(worldName.trim())) {
                return true;
            }
        } catch (Throwable ex) {
            return true;
        }
        UUID playerId;
        try {
            playerId = player.getUniqueId();
        } catch (Throwable ex) {
            return true;
        }
        if (playerId == null) {
            return true;
        }
        try {
            Object active =
                    raidPlugin
                            .getClass()
                            .getMethod("isActiveRaidParticipant", UUID.class)
                            .invoke(raidPlugin, playerId);
            if (!(active instanceof Boolean result)) {
                return true;
            }
            return result;
        } catch (Throwable ex) {
            return true;
        }
    }
}
