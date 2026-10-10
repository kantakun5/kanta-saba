package dev.fugu.rpg.jobskill;

import dev.fugu.rpg.hunt.HuntBossKit;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** Miner hunt 急所: marked entities take extra player damage. */
public final class JobSkillWeakPointListener implements Listener {
    static final double BONUS = 1.25;
    static final int DURATION_MS = 8000;

    private final Map<UUID, Long> until = new ConcurrentHashMap<>();

    public void mark(LivingEntity target) {
        until.put(target.getUniqueId(), System.currentTimeMillis() + DURATION_MS);
        target.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 8 * 20, 0, false, true, true));
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player)) {
            return;
        }
        Long exp = until.get(event.getEntity().getUniqueId());
        if (exp == null) {
            return;
        }
        if (event.getEntity().getScoreboardTags().contains(HuntBossKit.HARDEN_TAG)) {
            return;
        }
        if (exp <= System.currentTimeMillis()) {
            until.remove(event.getEntity().getUniqueId());
            return;
        }
        event.setDamage(event.getDamage() * BONUS);
    }
}
