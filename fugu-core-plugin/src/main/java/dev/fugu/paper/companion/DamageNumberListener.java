package dev.fugu.paper.companion;

import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/** Floating outgoing-damage numbers at the victim, visible to the attacker. */
public final class DamageNumberListener implements Listener {
    private static final int LIFE_TICKS = 18;
    private final JavaPlugin plugin;
    private final CompanionHudPublisher hud;

    public DamageNumberListener(JavaPlugin plugin, CompanionHudPublisher hud) {
        this.plugin = plugin;
        this.hud = hud;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent event) {
        Player attacker = attackerOf(event.getDamager());
        if (attacker == null) {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity victim) || victim instanceof ArmorStand) {
            return;
        }
        if (victim.getUniqueId().equals(attacker.getUniqueId())) {
            return;
        }
        double amount = event.getFinalDamage();
        if (amount <= 0) {
            return;
        }
        boolean fatal = victim.getHealth() - amount <= 0;
        DamageNumbers.Hit hit = new DamageNumbers.Hit(amount, event.isCritical(), fatal);
        spawnHologram(attacker, victim, hit);
        if (hud != null) {
            hud.recordOutgoingHit(attacker, hit);
        }
    }

    private void spawnHologram(Player attacker, LivingEntity victim, DamageNumbers.Hit hit) {
        Location at = victim.getEyeLocation().add(0, 0.35, 0);
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        at.add(rng.nextDouble(-0.35, 0.35), rng.nextDouble(0.0, 0.15), rng.nextDouble(-0.35, 0.35));
        if (at.getWorld() == null) {
            return;
        }
        NamedTextColor color =
                hit.fatal()
                        ? NamedTextColor.RED
                        : hit.crit() ? NamedTextColor.GOLD : NamedTextColor.YELLOW;
        String text = DamageNumbers.formatHit(hit);
        float scale = DamageNumbers.hologramScale(hit);
        int bgAlpha = hit.fatal() ? 40 : 120;
        byte opacity = (byte) DamageNumbers.hologramTextOpacity(hit);
        TextDisplay display =
                at.getWorld()
                        .spawn(
                                at,
                                TextDisplay.class,
                                d -> {
                                    d.text(
                                            hit.fatal()
                                                    ? Component.text(text, color)
                                                    : Component.text(text, color, TextDecoration.BOLD));
                                    d.setBillboard(Display.Billboard.CENTER);
                                    d.setAlignment(TextDisplay.TextAlignment.CENTER);
                                    d.setViewRange(24f);
                                    d.setPersistent(false);
                                    d.setInvulnerable(true);
                                    d.setGravity(false);
                                    d.setShadowed(false);
                                    d.setSeeThrough(true);
                                    d.setDefaultBackground(false);
                                    d.setBackgroundColor(Color.fromARGB(bgAlpha, 0, 0, 0));
                                    d.setTextOpacity(opacity);
                                    d.setLineWidth(80);
                                    d.setTeleportDuration(1);
                                    d.setTransformation(
                                            new Transformation(
                                                    new Vector3f(0f, 0f, 0f),
                                                    new AxisAngle4f(0f, 0f, 1f, 0f),
                                                    new Vector3f(scale, scale, scale),
                                                    new AxisAngle4f(0f, 0f, 1f, 0f)));
                                });
        try {
            display.setVisibleByDefault(false);
            attacker.showEntity(plugin, display);
        } catch (RuntimeException ignored) {
            // older Paper: everyone nearby sees the number
        }
        new org.bukkit.scheduler.BukkitRunnable() {
            @Override
            public void run() {
                if (!display.isValid() || display.getTicksLived() >= LIFE_TICKS) {
                    if (display.isValid()) {
                        display.remove();
                    }
                    cancel();
                    return;
                }
                display.teleport(display.getLocation().add(0, 0.05, 0));
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    private static Player attackerOf(Entity damager) {
        if (damager instanceof Player player) {
            return player;
        }
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Player player) {
            return player;
        }
        return null;
    }
}
