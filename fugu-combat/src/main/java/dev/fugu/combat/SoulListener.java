package dev.fugu.combat;

import dev.fugu.combat.core.CombatPlayer;
import java.util.Set;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** Souls, join/quit persistence, death reset. */
public final class SoulListener implements Listener {
    private final CombatConfig config;
    private final PlayerCombatStore store;
    private final SoulService souls;
    private final PassiveService passives;
    private final CooldownService cooldowns;
    private final CombatDamageListener damage;
    private MailboxRewards mailbox;
    private CombatModeService modeService;
    private CombatTreeService treeService;
    private ComboMacroService macroService;
    private SkillService skillService;

    public SoulListener(
            CombatConfig config,
            PlayerCombatStore store,
            SoulService souls,
            PassiveService passives,
            CooldownService cooldowns,
            CombatDamageListener damage) {
        this.config = config;
        this.store = store;
        this.souls = souls;
        this.passives = passives;
        this.cooldowns = cooldowns;
        this.damage = damage;
    }

    public void setMailbox(MailboxRewards mailbox) {
        this.mailbox = mailbox;
    }

    public void setModeService(CombatModeService modeService) {
        this.modeService = modeService;
    }

    public void setTreeService(CombatTreeService treeService) {
        this.treeService = treeService;
    }

    public void setMacroService(ComboMacroService macroService) {
        this.macroService = macroService;
    }

    public void setSkillService(SkillService skillService) {
        this.skillService = skillService;
    }

    public void setSkills(SkillService skillService) {
        this.skillService = skillService;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onKill(EntityDeathEvent event) {
        LivingEntity dead = event.getEntity();
        Set<String> tags = dead.getScoreboardTags();
        if (dead instanceof ArmorStand
                || tags.contains(TrainingDummyService.TAG_DUMMY)
                || tags.contains(NecroMinionManager.TAG_MINION)) {
            return;
        }
        Player killer = dead.getKiller();
        if (killer == null) {
            return;
        }
        CombatPlayer data = store.getOrCreate(killer);
        if (data.job() == null || !data.job().implemented()) {
            return;
        }
        boolean raidBoss = tags.contains("fugu_raid_boss");
        boolean raidElite = tags.contains("fugu_raid_elite");
        boolean elite =
                raidBoss
                        || raidElite
                        || tags.contains("fugu_elite_leader")
                        || tags.contains("fugu_combat_crazy_elite")
                        || tags.contains("fugu_elite")
                        || tags.contains("fugu_hunt_boss");
        souls.add(killer, elite ? config.soulPerEliteKill() : config.soulPerKill());
        if (skillService != null && skillService.priestExecutor().hasSoulBlessing(killer)) {
            souls.add(killer, 5);
        }
        if (data.hasPassive(PassiveService.PREDATOR)) {
            souls.add(killer, 15);
            killer.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 60, 1, false, true, true));
        }
        boolean participationRewarded =
                tags.contains(CrazyEliteService.TAG_BUFFED)
                        || tags.contains("fugu_elite_leader")
                        || tags.contains("fugu_hunt_boss");
        if (treeService != null && !participationRewarded) {
            long xp;
            String source;
            if (raidBoss) {
                xp = 500L;
                source = "レイドボス討伐";
            } else if (raidElite) {
                xp = 150L;
                source = "レイド精英討伐";
            } else if (elite) {
                xp = 120L;
                source = "精英討伐";
            } else {
                xp = 25L;
                source = "討伐";
            }
            treeService.grantCombatXp(killer, xp, source);
            treeService.grantJobXp(killer, data.job(), xp);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        if (macroService != null) {
            macroService.stop(event.getEntity().getUniqueId());
        }
        if (skillService != null) {
            skillService.clear(event.getEntity().getUniqueId());
        }
        souls.clear(event.getEntity().getUniqueId());
        souls.set(event.getEntity(), 0);
        store.save(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        store.getOrCreate(player);
        if (treeService != null) {
            treeService.syncAndMigrate(player);
        }
        passives.apply(player);
        souls.set(player, Math.min(souls.souls(player), souls.cap(player)));
        if (mailbox != null) {
            mailbox.deliverPending(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        store.save(player);
        store.flush();
        cooldowns.clear(player.getUniqueId());
        damage.clear(player.getUniqueId());
        souls.clear(player.getUniqueId());
        if (modeService != null) {
            modeService.clear(player.getUniqueId());
        }
        if (macroService != null) {
            macroService.stop(player.getUniqueId());
        }
        if (skillService != null) {
            skillService.clear(player.getUniqueId());
        }
        passives.clear(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        passives.apply(event.getPlayer());
    }
}
