package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

/** Souls, join/quit persistence, death reset. */
public final class SoulListener implements Listener {
    private final CombatConfig config;
    private final PlayerCombatStore store;
    private final SoulService souls;
    private final PassiveService passives;
    private final CooldownService cooldowns;
    private final CombatDamageListener damage;
    private final SkillService skills;
    private final MailboxRewards mailbox;

    public SoulListener(
            CombatConfig config,
            PlayerCombatStore store,
            SoulService souls,
            PassiveService passives,
            CooldownService cooldowns,
            CombatDamageListener damage,
            SkillService skills,
            MailboxRewards mailbox) {
        this.config = config;
        this.store = store;
        this.souls = souls;
        this.passives = passives;
        this.cooldowns = cooldowns;
        this.damage = damage;
        this.skills = skills;
        this.mailbox = mailbox;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onKill(EntityDeathEvent event) {
        Player killer = event.getEntity().getKiller();
        if (killer == null) {
            return;
        }
        CombatPlayer data = store.getOrCreate(killer);
        if (data.job() != CombatJob.HUNTER) {
            return;
        }
        boolean leader = event.getEntity().getScoreboardTags().contains("fugu_elite_leader");
        souls.add(killer, leader ? config.soulPerEliteKill() : config.soulPerKill());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        souls.set(event.getEntity(), 0);
        store.save(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        store.getOrCreate(player);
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
        if (skills != null) {
            skills.clearPlayer(player.getUniqueId());
        }
        passives.clear(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        passives.apply(event.getPlayer());
    }
}
