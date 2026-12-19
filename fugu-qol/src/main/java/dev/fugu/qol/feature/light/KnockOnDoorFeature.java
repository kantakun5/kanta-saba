package dev.fugu.qol.feature.light;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.store.PlayerPrefsStore;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Q-08 KnockOnDoor (B-243a §3.1, user-confirmed 2026-12-13): in SURVIVAL/ADVENTURE, a
 * non-sneaking player without an axe left-clicking a door or trapdoor produces a material-based
 * hit sound plus a few particles. Purely observational at MONITOR: mining progress, open state
 * and block data are never modified. Per-player cooldown defaults to 500ms (configurable).
 */
public final class KnockOnDoorFeature implements Listener {

    public enum KnockKind {
        WOOD,
        METAL,
        COPPER,
        BAMBOO,
        NETHER_WOOD,
        GENERIC
    }

    /** True for door / trapdoor material names. */
    public static boolean isKnockable(String materialName) {
        return materialName != null && (materialName.endsWith("_DOOR") || materialName.endsWith("_TRAPDOOR"));
    }

    /** Material-family sound classification (order matters: bamboo/copper/iron before generic wood). */
    public static KnockKind knockKindOf(String materialName) {
        if (materialName == null) {
            return KnockKind.GENERIC;
        }
        String name = materialName.toUpperCase(java.util.Locale.ROOT);
        if (name.contains("BAMBOO")) {
            return KnockKind.BAMBOO;
        }
        if (name.contains("COPPER")) {
            return KnockKind.COPPER;
        }
        if (name.contains("IRON")) {
            return KnockKind.METAL;
        }
        if (name.contains("CRIMSON") || name.contains("WARPED") || name.contains("NETHER")) {
            return KnockKind.NETHER_WOOD;
        }
        if (name.contains("WOOD") || name.contains("DOOR") || name.contains("TRAPDOOR")) {
            // Wooden doors (oak/spruce/.../mangrove/cherry/pale oak) and wooden trapdoors.
            return KnockKind.WOOD;
        }
        return KnockKind.GENERIC;
    }

    public static Sound soundOf(KnockKind kind) {
        return switch (kind) {
            case METAL -> Sound.BLOCK_METAL_HIT;
            case COPPER -> Sound.BLOCK_COPPER_HIT;
            case BAMBOO -> Sound.BLOCK_BAMBOO_WOOD_HIT;
            case NETHER_WOOD -> Sound.BLOCK_NETHER_WOOD_HIT;
            case WOOD, GENERIC -> Sound.BLOCK_WOOD_HIT;
        };
    }

    /** Pure cooldown predicate: allowed when no prior knock or the interval has elapsed. */
    public static boolean cooldownElapsed(long lastMs, long nowMs, long cooldownMs) {
        return lastMs < 0L || nowMs - lastMs >= Math.max(0L, cooldownMs);
    }

    private final Supplier<QolConfig> configSupplier;
    private final PlayerPrefsStore prefs;
    private final BooleanSupplier intakeOpenSupplier;
    private final ConcurrentHashMap<UUID, Long> lastKnockByPlayer = new ConcurrentHashMap<>();

    public KnockOnDoorFeature(Supplier<QolConfig> configSupplier, PlayerPrefsStore prefs) {
        this(configSupplier, prefs, () -> true);
    }

    /** Intake-supplying variant: knock effects require an open intake. */
    public KnockOnDoorFeature(
            Supplier<QolConfig> configSupplier, PlayerPrefsStore prefs, BooleanSupplier intakeOpenSupplier) {
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.prefs = prefs;
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.LEFT_CLICK_BLOCK || !event.hasBlock()) {
            return;
        }
        Player player = event.getPlayer();
        if (player.getGameMode() != GameMode.SURVIVAL && player.getGameMode() != GameMode.ADVENTURE) {
            return;
        }
        if (player.isSneaking()) {
            return;
        }
        ItemStack held = event.getItem();
        if (held != null && held.getType().name().endsWith("_AXE")) {
            return; // axes keep their chopping meaning
        }
        Block block = event.getClickedBlock();
        if (!isKnockable(block.getType().name())) {
            return;
        }
        QolConfig cfg = LightFeatureSupport.config(configSupplier);
        if (!LightFeatureSupport.isActive(
                configSupplier, prefs, QolConfig.Feature.Q08_KNOCK_ON_DOOR, player.getUniqueId(), block.getWorld().getName(), intakeOpenSupplier)) {
            return;
        }
        long now = System.currentTimeMillis();
        UUID playerId = player.getUniqueId();
        Long last = lastKnockByPlayer.get(playerId);
        long cooldown = cfg.knockOnDoorCooldownMs();
        if (!cooldownElapsed(last == null ? -1L : last, now, cooldown)) {
            return;
        }
        lastKnockByPlayer.put(playerId, now);
        try {
            block.getWorld().playSound(block.getLocation(), soundOf(knockKindOf(block.getType().name())), 0.7f, 1.0f);
            block.getWorld().spawnParticle(Particle.SMOKE, block.getLocation().add(0.5, 0.5, 0.5), 3, 0.2, 0.2, 0.2, 0.01);
        } catch (RuntimeException ignored) {
            // Cosmetic only; observation must never fail the interaction.
        }
    }

    /** Test/maintenance hook: forget a player's cooldown timestamp (player quit). */
    public void forget(UUID playerId) {
        if (playerId != null) {
            lastKnockByPlayer.remove(playerId);
        }
    }

    static boolean isAxe(Material material) {
        return material != null && material.name().endsWith("_AXE");
    }
}
