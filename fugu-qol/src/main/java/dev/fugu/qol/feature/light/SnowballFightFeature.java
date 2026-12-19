package dev.fugu.qol.feature.light;

import dev.fugu.qol.QolConfig;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Snowball;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Q-15 SnowballFight (B-243a §3.1): a pure vanilla snowball thrown by a player turns its hit
 * into colored snow-burst particles + snow sound only (damage cancelled at LOW). Blazes are
 * always excluded (vanilla blaze combat protection, HP untouched, no effect), as are
 * SPI-protected / directly-protected targets (pet-owner PDC, tamed, trusted fox, trader,
 * invulnerable) — those keep the event completely untouched. Each snowball entity plays the
 * effect strictly once (bounded LRU, capacity 2048).
 */
public final class SnowballFightFeature implements Listener {

    public static final int SHOWN_CAPACITY = 2048;

    /** Snapshot of everything that must be empty for a snowball to count as pure vanilla. */
    public record SnowballSnapshot(
            boolean shooterIsPlayer,
            int entityPdcKeyCount,
            int entityTagCount,
            boolean entityHasCustomName,
            int itemPdcKeyCount,
            boolean itemHasCustomName,
            boolean itemHasCustomModelData) {

        public boolean isPureVanilla() {
            return shooterIsPlayer
                    && entityPdcKeyCount == 0
                    && entityTagCount == 0
                    && !entityHasCustomName
                    && itemPdcKeyCount == 0
                    && !itemHasCustomName
                    && !itemHasCustomModelData;
        }
    }

    public static boolean isBlaze(String entityTypeName) {
        return "BLAZE".equals(entityTypeName);
    }

    /** Bounded exactly-once tracker for snowball effect playback. */
    static final class ShownOnceTracker {
        private final LinkedHashMap<UUID, Boolean> seen =
                new LinkedHashMap<>(128, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<UUID, Boolean> eldest) {
                        return size() > SHOWN_CAPACITY;
                    }
                };

        /** {@code true} only the first time a snowball UUID is presented. */
        synchronized boolean tryMark(UUID snowballId) {
            if (snowballId == null) {
                return false;
            }
            return seen.putIfAbsent(snowballId, Boolean.TRUE) == null;
        }

        synchronized int size() {
            return seen.size();
        }
    }

    private final Supplier<QolConfig> configSupplier;
    private final LightQolPorts.Ports ports;
    private final BooleanSupplier intakeOpenSupplier;
    private final ShownOnceTracker shown = new ShownOnceTracker();

    public SnowballFightFeature(Supplier<QolConfig> configSupplier, LightQolPorts.Ports ports) {
        this(configSupplier, ports, () -> true);
    }

    /** Intake-supplying variant: snowball effects require an open intake. */
    public SnowballFightFeature(
            Supplier<QolConfig> configSupplier, LightQolPorts.Ports ports, BooleanSupplier intakeOpenSupplier) {
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.ports = ports == null ? LightQolPorts.Ports.FAIL_CLOSED : ports;
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Snowball snowball)) {
            return;
        }
        Entity victim = event.getEntity();
        if (isBlaze(victim.getType().name())) {
            return; // vanilla blaze protection: no cancel, no effect, HP untouched
        }
        if (!LightFeatureSupport.isActive(
                configSupplier,
                null,
                QolConfig.Feature.Q15_SNOWBALL_FIGHT,
                null,
                victim.getWorld().getName(),
                intakeOpenSupplier)) {
            return;
        }
        if (!ports.protection().queryEntity(victim.getUniqueId(), victim.getType().name()).isProvenUnowned()) {
            return; // OWNED or UNKNOWN: event stays completely untouched
        }
        if (DirectEntityProtection.isDirectlyProtected(victim)) {
            return;
        }
        SnowballSnapshot snapshot = snapshotOf(snowball);
        if (!snapshot.isPureVanilla()) {
            return; // plugin-customized snowball: not ours to reinterpret
        }
        if (!shown.tryMark(snowball.getUniqueId())) {
            return; // strictly once per snowball entity
        }
        event.setCancelled(true);
        try {
            victim.getWorld().spawnParticle(
                    Particle.ITEM_SNOWBALL, victim.getLocation().add(0, 0.5, 0), 24, 0.35, 0.35, 0.35, 0.08);
            victim.getWorld().playSound(victim.getLocation(), Sound.BLOCK_SNOW_BREAK, 0.8f, 1.0f);
        } catch (RuntimeException ignored) {
            // Cosmetic only.
        }
    }

    static SnowballSnapshot snapshotOf(Snowball snowball) {
        boolean shooterIsPlayer = false;
        try {
            shooterIsPlayer = snowball.getShooter() instanceof Player;
        } catch (RuntimeException ignored) {
            shooterIsPlayer = false;
        }
        int entityPdc = 0;
        int tags = 0;
        boolean customName = false;
        try {
            entityPdc = snowball.getPersistentDataContainer().getKeys().size();
        } catch (RuntimeException ignored) {
            entityPdc = -1; // unreadable counts as non-vanilla (fail-closed)
        }
        try {
            tags = snowball.getScoreboardTags().size();
        } catch (RuntimeException ignored) {
            tags = -1;
        }
        try {
            customName = snowball.getCustomName() != null;
        } catch (RuntimeException ignored) {
            customName = true;
        }
        int itemPdc = 0;
        boolean itemName = false;
        boolean itemCmd = false;
        try {
            ItemStack item = snowball.getItem();
            ItemMeta meta = item == null ? null : item.getItemMeta();
            if (meta != null) {
                itemPdc = meta.getPersistentDataContainer().getKeys().size();
                itemName = meta.hasDisplayName();
                itemCmd = meta.hasCustomModelData();
            }
        } catch (RuntimeException ignored) {
            itemPdc = -1;
            itemName = true;
            itemCmd = true;
        }
        return new SnowballSnapshot(shooterIsPlayer, entityPdc, tags, customName, itemPdc, itemName, itemCmd);
    }
}
