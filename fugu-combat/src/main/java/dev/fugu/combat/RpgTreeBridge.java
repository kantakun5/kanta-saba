package dev.fugu.combat;

import dev.fugu.rpg.FuguRpgPlugin;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** Soft bridge to FuguRpg: delegates legacy ATK runes/reach and checks combat mode for job skills. */
public final class RpgTreeBridge {
    private final Function<UUID, Long> xpLookup;
    private final Function<UUID, Set<String>> unlockLookup;
    private volatile Plugin connectedPlugin;

    public RpgTreeBridge() {
        this.xpLookup = null;
        this.unlockLookup = null;
    }

    /** Test-friendly constructor for unit tests without a running Bukkit server. */
    public RpgTreeBridge(
            Function<UUID, Long> xpLookup, Function<UUID, Set<String>> unlockLookup) {
        this.xpLookup = xpLookup;
        this.unlockLookup = unlockLookup;
    }

    public boolean connect(Predicate<Player> combatModeChecker) {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguRpg");
        if (plugin == null || !plugin.isEnabled()) {
            connectedPlugin = null;
            return false;
        }
        try {
            if (RpgAccess.bind(plugin, combatModeChecker)) {
                connectedPlugin = plugin;
                return true;
            }
        } catch (LinkageError | RuntimeException ignored) {
            // FuguRpg absent or incompatible; remain gracefully disconnected.
        }
        connectedPlugin = null;
        return false;
    }

    public void disconnect() {
        Plugin plugin = connectedPlugin;
        connectedPlugin = null;
        if (plugin == null) {
            return;
        }
        try {
            RpgAccess.unbind(plugin);
        } catch (LinkageError | RuntimeException ignored) {
            // ignore on shutdown
        }
    }

    public boolean isAvailable() {
        if (xpLookup != null || unlockLookup != null) {
            return true;
        }
        Plugin plugin = connectedPlugin;
        return plugin != null && plugin.isEnabled();
    }

    public long liveLifetimeXp(UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        if (xpLookup != null) {
            Long val = xpLookup.apply(playerId);
            return val == null ? 0L : Math.max(0L, val);
        }
        Plugin plugin = connectedPlugin;
        if (plugin == null || !plugin.isEnabled()) {
            return 0L;
        }
        try {
            return RpgAccess.liveLifetimeXp(plugin, playerId);
        } catch (LinkageError | RuntimeException ignored) {
            return 0L;
        }
    }

    public Set<String> legacyAttackUnlocks(UUID playerId) {
        if (playerId == null) {
            return Set.of();
        }
        if (unlockLookup != null) {
            Set<String> set = unlockLookup.apply(playerId);
            return set == null ? Set.of() : set;
        }
        Plugin plugin = connectedPlugin;
        if (plugin == null || !plugin.isEnabled()) {
            return Set.of();
        }
        try {
            return RpgAccess.legacyAttackUnlocks(plugin, playerId);
        } catch (LinkageError | RuntimeException ignored) {
            return Set.of();
        }
    }

    /** Isolated class so FuguRpgPlugin is only resolved when FuguRpg is actually enabled. */
    private static final class RpgAccess {
        private static boolean bind(Plugin plugin, Predicate<Player> combatModeChecker) {
            if (!(plugin instanceof FuguRpgPlugin rpg)) {
                return false;
            }
            rpg.setAttackDelegatedToCombat(true);
            rpg.setCombatModeChecker(combatModeChecker);
            return true;
        }

        private static void unbind(Plugin plugin) {
            if (plugin instanceof FuguRpgPlugin rpg) {
                rpg.setAttackDelegatedToCombat(false);
                rpg.setCombatModeChecker(p -> false);
            }
        }

        private static long liveLifetimeXp(Plugin plugin, UUID playerId) {
            if (plugin instanceof FuguRpgPlugin rpg && rpg.lifetimeXpStore() != null) {
                return Math.max(0L, rpg.lifetimeXpStore().get(playerId));
            }
            return 0L;
        }

        private static Set<String> legacyAttackUnlocks(Plugin plugin, UUID playerId) {
            if (plugin instanceof FuguRpgPlugin rpg && rpg.attackTree() != null) {
                return rpg.attackTree().unlocked(playerId);
            }
            return Set.of();
        }
    }
}
