package dev.fugu.rpg.jobskill;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** Explorer glow pulse while 洞窟見え is active. */
public final class JobSkillAuraListener implements Listener {
    static final int GLOW_RADIUS = 24;

    private final JobSkillModes modes;
    private final EncounterGate encounter;

    public JobSkillAuraListener(Plugin plugin, JobSkillModes modes, EncounterGate encounter) {
        this.modes = modes;
        this.encounter = encounter;
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::pulse, 20L, 20L);
    }

    private void pulse() {
        for (Player player : org.bukkit.Bukkit.getOnlinePlayers()) {
            if (!modes.isActive(player.getUniqueId(), JobSkillType.EXPLORER)) {
                continue;
            }
            int r = encounter.isInEncounter(player.getUniqueId()) ? 32 : GLOW_RADIUS;
            for (Entity e : player.getWorld().getNearbyEntities(player.getLocation(), r, r, r)) {
                if (e instanceof Monster m) {
                    m.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 40, 0, false, false, true));
                }
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        modes.clear(event.getPlayer().getUniqueId());
    }
}
