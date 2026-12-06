package dev.fugu.combat;

import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.SkillDefinition;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Action-bar soul/cooldown display. Paper-only fallback.
 *
 * <p>B-133: while a raid or a co-op hunt owns the action bar, this HUD must stay silent so it does
 * not overwrite the raid extraction timer or the hunt support/flash lines.
 */
public final class CombatHud {
    static final String RAID_WORLD = "fugu_raid";
    static final String RAID_PLUGIN = "FuguRaid";
    static final String RPG_PLUGIN = "FuguRpg";
    /** Forward-compatible soft signal for hunt participants (the plugin method is preferred). */
    static final String HUNT_PARTICIPANT_TAG = "fugu_hunt_participant";

    private final JavaPlugin plugin;
    private final PlayerCombatStore store;
    private final SoulService souls;
    private final CooldownService cooldowns;
    private BukkitTask task;

    public CombatHud(
            JavaPlugin plugin,
            PlayerCombatStore store,
            SoulService souls,
            CooldownService cooldowns) {
        this.plugin = plugin;
        this.store = store;
        this.souls = souls;
        this.cooldowns = cooldowns;
    }

    public void start() {
        if (task != null) {
            return;
        }
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 10L, 10L);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    /**
     * True when the combat action bar must not be sent.
     *
     * <p>Suppressed in the raid world, for an active FuguRaid participant, and for an active FuguRpg
     * hunt participant. Missing/older plugins and reflection failures resolve to {@code false}, so
     * the HUD keeps working when soft dependencies are absent.
     */
    public boolean shouldSuppressActionBar(Player player) {
        if (player == null) {
            return false;
        }
        String worldName = null;
        try {
            worldName = player.getWorld() == null ? null : player.getWorld().getName();
        } catch (RuntimeException ignored) {
            // unloaded world: fall through to the plugin checks
        }
        return shouldSuppressActionBar(
                worldName, isActiveRaidParticipant(player), isActiveHuntParticipant(player));
    }

    /** Pure decision helper for tests. */
    static boolean shouldSuppressActionBar(String worldName, boolean inRaid, boolean inHunt) {
        if (worldName != null && RAID_WORLD.equalsIgnoreCase(worldName.trim())) {
            return true;
        }
        return inRaid || inHunt;
    }

    private void tick() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (shouldSuppressActionBar(player)) {
                continue;
            }
            CombatPlayer data = store.get(player.getUniqueId());
            if (data == null || data.job() == null) {
                continue;
            }
            player.sendActionBar(Component.text(line(player, data), NamedTextColor.GOLD));
        }
    }

    private String line(Player player, CombatPlayer data) {
        StringBuilder out = new StringBuilder();
        out.append("ソウル ").append(souls.souls(player)).append('/').append(souls.cap(player));
        data.ensureLoadout();
        for (int slot = 0; slot < 6; slot++) {
            String skillId = data.loadout().get(slot);
            if (skillId == null || skillId.isBlank()) {
                continue;
            }
            Optional<SkillDefinition> definition = HunterSkills.byId(skillId);
            if (definition.isEmpty()) {
                continue;
            }
            long remaining = cooldowns.remainingMillis(player.getUniqueId(), skillId);
            out.append("  ")
                    .append(definition.get().name())
                    .append(' ')
                    .append(remaining <= 0 ? "OK" : String.format(java.util.Locale.ROOT, "%.1f", remaining / 1000.0));
        }
        return out.toString();
    }

    private static boolean isActiveRaidParticipant(Player player) {
        Plugin raid = pluginOrNull(RAID_PLUGIN);
        if (raid == null) {
            return false;
        }
        try {
            if (!raid.isEnabled()) {
                return false;
            }
        } catch (RuntimeException ex) {
            return false;
        }
        UUID playerId = playerId(player);
        if (playerId == null) {
            return false;
        }
        return invokeBoolean(raid, "isActiveRaidParticipant", UUID.class, playerId);
    }

    private static boolean isActiveHuntParticipant(Player player) {
        Plugin rpg = pluginOrNull(RPG_PLUGIN);
        if (rpg != null) {
            boolean enabled;
            try {
                enabled = rpg.isEnabled();
            } catch (RuntimeException ex) {
                enabled = false;
            }
            if (enabled) {
                UUID playerId = playerId(player);
                if (playerId != null
                        && invokeBoolean(rpg, "isActiveHuntParticipant", UUID.class, playerId)) {
                    return true;
                }
            }
        }
        // Older FuguRpg jars expose no method: accept the soft scoreboard tag when present.
        try {
            return player.getScoreboardTags().contains(HUNT_PARTICIPANT_TAG);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static Plugin pluginOrNull(String name) {
        try {
            var manager = Bukkit.getPluginManager();
            return manager == null ? null : manager.getPlugin(name);
        } catch (Throwable ex) {
            return null;
        }
    }

    private static UUID playerId(Player player) {
        try {
            return player.getUniqueId();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static boolean invokeBoolean(Plugin plugin, String method, Class<?> param, Object arg) {
        try {
            Method reflected = plugin.getClass().getMethod(method, param);
            Object result = reflected.invoke(plugin, arg);
            return result instanceof Boolean value && value;
        } catch (Throwable ex) {
            // Missing method / refused access / old jar: never suppress on an unknown state.
            return false;
        }
    }
}
