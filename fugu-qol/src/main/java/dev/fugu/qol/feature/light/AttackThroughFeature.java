package dev.fugu.qol.feature.light;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.store.PlayerPrefsStore;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;

/**
 * Q-05 AttackThrough (B-243a §3.1): a left-click through non-colliding blocks (grass, flowers,
 * vines, ...) delegates exactly one primary attack to the first-hit eligible entity via Paper
 * 26.2 {@link LivingEntity#attack(Entity)} (vanilla cooldown / invulnerability frames /
 * {@code EntityDamageByEntityEvent} pipeline fully inherited; no attack-speed bypass).
 *
 * <p>Fail-closed closure proof before delegating: ATK06/ATK07 / mage-bolt / channeling /
 * wind-burst inputs stay out (port + local wind-burst check); the first ray-trace hit must be
 * the target (a solid shielding block or a nearer ineligible entity aborts); the primary action
 * set S1 (sweep box + Bridge-derived reach radii + mace-smash box) must lie entirely in loaded
 * chunks and contain no other player, no protected/UNKNOWN entity (port + direct PDC checks),
 * no thorns/Guardian retaliation source, and no active/unknown retaliation or thorns-reflection
 * state. Any doubt = no-op.
 */
public final class AttackThroughFeature implements Listener {

    public static final double MAX_REACH = 4.5;
    public static final double MACE_SMASH_RADIUS = 5.0;
    public static final double MACE_FALL_THRESHOLD = 1.5;

    /** Non-colliding / see-through block material names that never shield the ray. */
    static final Set<String> TRANSPARENT_MATERIALS =
            Set.of(
                    "SHORT_GRASS", "TALL_GRASS", "FERN", "LARGE_FERN", "SNOW", "POWDER_SNOW",
                    "POPPY", "DANDELION", "BLUE_ORCHID", "ALLIUM", "AZURE_BLUET", "RED_TULIP",
                    "ORANGE_TULIP", "WHITE_TULIP", "PINK_TULIP", "OXEYE_DAISY", "CORNFLOWER",
                    "LILY_OF_THE_VALLEY", "TORCHFLOWER", "SUNFLOWER", "LILAC", "ROSE_BUSH", "PEONY",
                    "PITCHER_PLANT", "SWEET_BERRY_BUSH", "GLOW_LICHEN", "SCULK_VEIN", "VINE",
                    "TWISTING_VINES", "TWISTING_VINES_PLANT", "WEEPING_VINES", "WEEPING_VINES_PLANT",
                    "KELP", "KELP_PLANT", "SEAGRASS", "TALL_SEAGRASS", "CRIMSON_ROOTS", "WARPED_ROOTS",
                    "NETHER_SPROUTS", "HANGING_ROOTS", "SPORE_BLOSSOM", "BIG_DRIPLEAF", "BIG_DRIPLEAF_STEM",
                    "SMALL_DRIPLEAF", "PINK_PETALS", "WILDFLOWERS", "LEAF_LITTER", "BUSH", "FIREFLY_BUSH",
                    "CACTUS_FLOWER", "SHORT_DRY_GRASS", "TALL_DRY_GRASS");

    public static boolean isTransparentMaterial(String materialName) {
        if (materialName == null) {
            return false;
        }
        String name = materialName.toUpperCase(Locale.ROOT);
        return TRANSPARENT_MATERIALS.contains(name)
                || name.endsWith("_VINE")
                || name.endsWith("_VINES")
                || name.endsWith("_TULIP")
                || name.endsWith("_FLOWER")
                || name.endsWith("_SAPLING");
    }

    /** Wind-burst exclusion: mace (or enchanted) strike while falling at least 1.5 blocks. */
    public static boolean isWindBurstExcluded(boolean maceOrWindBurstLevel, double fallDistance) {
        return maceOrWindBurstLevel && Double.isFinite(fallDistance) && fallDistance >= MACE_FALL_THRESHOLD;
    }

    public static boolean hasThornsLevel(int thornsLevel) {
        return thornsLevel > 0;
    }

    public static boolean isGuardianType(String entityTypeName) {
        return "GUARDIAN".equals(entityTypeName) || "ELDER_GUARDIAN".equals(entityTypeName);
    }

    /** Pure closure verdict: every leg must be provably clean for the delegation to proceed. */
    public record ClosureInput(
            boolean reachProven,
            boolean allChunksLoaded,
            boolean anyOtherPlayer,
            boolean anyProtectedOrUnknown,
            boolean anyThornsOrGuardian,
            boolean retaliationUnproven) {}

    public static boolean closurePasses(ClosureInput input) {
        return input != null
                && input.reachProven()
                && input.allChunksLoaded()
                && !input.anyOtherPlayer()
                && !input.anyProtectedOrUnknown()
                && !input.anyThornsOrGuardian()
                && !input.retaliationUnproven();
    }

    /** Chunk-range containment over a box (pure; {@code chunkLoaded} is the world's probe). */
    public static boolean allChunksLoaded(BoundingBox box, BiPredicate<Integer, Integer> chunkLoaded) {
        if (box == null || chunkLoaded == null) {
            return false;
        }
        int minCx = ((int) Math.floor(box.getMinX())) >> 4;
        int maxCx = ((int) Math.floor(box.getMaxX())) >> 4;
        int minCz = ((int) Math.floor(box.getMinZ())) >> 4;
        int maxCz = ((int) Math.floor(box.getMaxZ())) >> 4;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                boolean loaded;
                try {
                    loaded = chunkLoaded.test(cx, cz);
                } catch (RuntimeException | LinkageError ex) {
                    return false; // unprovable -> UNKNOWN direction (fail-closed)
                }
                if (!loaded) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * 3-axis closure box: the given radius extends along X, Y <i>and</i> Z (no ±1.0m height cut),
     * so a protected entity diagonally above/below within the sweeping/piercing radius is inside
     * S1 and aborts the delegation. Non-finite radii collapse to a zero box at the center.
     */
    public static BoundingBox boxAroundCenter(double centerX, double centerY, double centerZ, double radius) {
        double r = Double.isFinite(radius) ? Math.max(0.0, radius) : 0.0;
        return new BoundingBox(centerX - r, centerY - r, centerZ - r, centerX + r, centerY + r, centerZ + r);
    }

    /** Location-based 3-axis box (see {@link #boxAroundCenter}). */
    public static BoundingBox boxAround3Axis(Location center, double radius) {
        return boxAroundCenter(center.getX(), center.getY(), center.getZ(), radius);
    }

    /** Pure point-in-box test over plain coordinates (unit-testable without a world). */
    public static boolean pointInBox(
            double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
            double x, double y, double z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    private final Supplier<QolConfig> configSupplier;
    private final PlayerPrefsStore prefs;
    private final LightQolPorts.Ports ports;
    private final BooleanSupplier intakeOpenSupplier;
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();

    public AttackThroughFeature(
            Supplier<QolConfig> configSupplier, PlayerPrefsStore prefs, LightQolPorts.Ports ports) {
        this(configSupplier, prefs, ports, () -> true);
    }

    /** Intake-supplying variant: the feature stays inert while the intake is closed. */
    public AttackThroughFeature(
            Supplier<QolConfig> configSupplier,
            PlayerPrefsStore prefs,
            LightQolPorts.Ports ports,
            BooleanSupplier intakeOpenSupplier) {
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.prefs = prefs;
        this.ports = ports == null ? LightQolPorts.Ports.FAIL_CLOSED : ports;
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.LEFT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        World world = player.getWorld();
        if (!LightFeatureSupport.isActive(
                configSupplier, prefs, QolConfig.Feature.Q05_ATTACK_THROUGH, player.getUniqueId(), world.getName(), intakeOpenSupplier)) {
            return;
        }
        UUID playerId = player.getUniqueId();
        // ATK06/ATK07, mage bolt, channeling (port composite). Fail-closed default = excluded.
        if (ports.combatExclusion().isPrimaryAttackExcluded(playerId)) {
            return;
        }
        ItemStack mainHand = player.getInventory().getItemInMainHand();
        boolean maceLike = mainHand != null && mainHand.getType().name().endsWith("_MACE");
        double fall = 0.0;
        try {
            fall = player.getFallDistance();
        } catch (RuntimeException ignored) {
            fall = 0.0;
        }
        // Local wind-burst guard (enchant level via meta when readable; mace+fall is the core case).
        boolean windBurst = maceLike || hasWindBurstEnchant(mainHand);
        if (isWindBurstExcluded(windBurst, fall)) {
            return;
        }
        if (!inFlight.add(playerId)) {
            return; // reentrancy guard: at most one delegation per player at a time
        }
        try {
            delegate(player, event);
        } finally {
            inFlight.remove(playerId);
        }
    }

    private void delegate(Player player, PlayerInteractEvent event) {
        World world = player.getWorld();
        Location eye = player.getEyeLocation();
        RayTraceResult hit;
        try {
            hit =
                    world.rayTrace(
                            eye,
                            eye.getDirection(),
                            MAX_REACH,
                            FluidCollisionMode.NEVER,
                            false,
                            0.1,
                            e -> e != player && !(e instanceof org.bukkit.entity.Projectile));
        } catch (RuntimeException ex) {
            return;
        }
        if (hit == null || hit.getHitEntity() == null) {
            return; // nothing eligible was the first hit (block or void first)
        }
        Block hitBlock = hit.getHitBlock();
        if (hitBlock != null && isShielding(hitBlock)) {
            return; // solid non-transparent block shields the target
        }
        Entity t1 = hit.getHitEntity();
        if (t1 instanceof Player || !(t1 instanceof LivingEntity)) {
            return; // only living non-player targets are delegable
        }
        if (!closurePasses(inspectClosure(player, world, t1, fallOf(player)))) {
            return;
        }
        event.setCancelled(true);
        player.attack(t1); // exactly one primary-attack delegation (Paper 26.2 LivingEntity#attack)
    }

    private ClosureInput inspectClosure(Player attacker, World world, Entity t1, double fallDistance) {
        UUID attackerId = attacker.getUniqueId();
        LightQolPorts.DurabilityPort.Reach reach =
                ports.durability().inspectMeleeDerivedReach(attackerId).validated();
        boolean reachProven = reach.isOk();
        // UNKNOWN reach collapses the whole proof (fail-closed): radii cannot be trusted.
        Set<UUID> s1Ids = new HashSet<>();
        boolean anyOtherPlayer = false;
        boolean anyProtectedOrUnknown = false;
        boolean anyThornsOrGuardian = false;
        boolean allChunksLoaded = true;
        java.util.List<BoundingBox> boxes = new java.util.ArrayList<>();
        try {
            boxes.add(t1.getBoundingBox().expand(1.0, 0.25, 1.0)); // vanilla sword sweep box
        } catch (RuntimeException | LinkageError ex) {
            // Sweep-box construction failed: S1 coverage is unprovable -> UNKNOWN (fail-closed).
            // T1 itself is still inspected below, but the closure can no longer pass.
            allChunksLoaded = false;
        }
        if (reachProven) {
            // 3-axis radius boxes (no ±1.0m height cut): sweeping around the attacker and the
            // piercing radius around the eye both extend the full radius along Y as well, so a
            // protected entity diagonally above the line of attack is inside S1.
            try {
                boxes.add(boxAround3Axis(attacker.getLocation(), reach.sweepingRadiusMeters()));
            } catch (RuntimeException | LinkageError ex) {
                allChunksLoaded = false;
            }
            try {
                boxes.add(boxAround3Axis(attacker.getEyeLocation(), reach.piercingMeters()));
            } catch (RuntimeException | LinkageError ex) {
                allChunksLoaded = false;
            }
        }
        if (fallDistance >= MACE_FALL_THRESHOLD) {
            try {
                boxes.add(boxAround(t1.getLocation(), MACE_SMASH_RADIUS, MACE_SMASH_RADIUS));
            } catch (RuntimeException | LinkageError ex) {
                allChunksLoaded = false;
            }
        }
        for (BoundingBox box : boxes) {
            if (!allChunksLoaded(box, (cx, cz) -> world.isChunkLoaded(cx, cz))) {
                allChunksLoaded = false;
            }
            try {
                for (Entity e : world.getNearbyEntities(box)) {
                    s1Ids.add(e.getUniqueId());
                }
            } catch (RuntimeException ex) {
                allChunksLoaded = false; // unprovable world state -> UNKNOWN direction
            }
        }
        s1Ids.add(t1.getUniqueId());
        boolean retaliationUnproven = false;
        // Attacker-side retaliation/thorns-reflection proofs.
        if (ports.retaliation().inspectDamageRetaliation(attackerId) != LightQolPorts.TriState.NO) {
            retaliationUnproven = true;
        }
        if (ports.durability().hasThornsReflection(attackerId) != LightQolPorts.TriState.NO) {
            retaliationUnproven = true;
        }
        for (UUID entityId : s1Ids) {
            if (entityId.equals(attackerId)) {
                continue;
            }
            Entity entity = world.getEntity(entityId);
            if (entity == null) {
                anyProtectedOrUnknown = true; // vanished mid-proof: cannot prove safety
                continue;
            }
            if (entity instanceof Player) {
                anyOtherPlayer = true;
                continue;
            }
            if (!ports.protection().queryEntity(entityId, entity.getType().name()).isProvenUnowned()) {
                anyProtectedOrUnknown = true;
            }
            if (DirectEntityProtection.isDirectlyProtected(entity)) {
                anyProtectedOrUnknown = true;
            }
            if (entity instanceof LivingEntity living) {
                if (isGuardianType(entity.getType().name()) || hasThornsArmor(living)) {
                    anyThornsOrGuardian = true;
                }
                if (ports.retaliation().inspectDamageRetaliation(entityId) != LightQolPorts.TriState.NO) {
                    retaliationUnproven = true;
                }
            }
        }
        return new ClosureInput(
                reachProven,
                allChunksLoaded,
                anyOtherPlayer,
                anyProtectedOrUnknown,
                anyThornsOrGuardian,
                retaliationUnproven);
    }

    private static boolean isShielding(Block block) {
        try {
            if (isTransparentMaterial(block.getType().name())) {
                return false;
            }
            return block.getType().isCollidable() && block.isSolid();
        } catch (RuntimeException ex) {
            return true; // unreadable block: assume shielding (fail-closed)
        }
    }

    private static boolean hasThornsArmor(LivingEntity living) {
        try {
            var equipment = living.getEquipment();
            if (equipment == null) {
                return false;
            }
            for (ItemStack piece : equipment.getArmorContents()) {
                if (piece != null
                        && piece.getType() != Material.AIR
                        && piece.getItemMeta() != null
                        && piece.getItemMeta().getEnchants().getOrDefault(Enchantment.THORNS, 0) > 0) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
            return true; // unreadable armor: cannot prove thorns-free
        }
        return false;
    }

    private static boolean hasWindBurstEnchant(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) {
            return false;
        }
        try {
            var meta = item.getItemMeta();
            if (meta == null) {
                return false;
            }
            for (Enchantment ench : meta.getEnchants().keySet()) {
                String key = ench.getKey().toString().toLowerCase(Locale.ROOT);
                if (key.contains("wind_burst")) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
            return false;
        }
        return false;
    }

    private static double fallOf(Player player) {
        try {
            return player.getFallDistance();
        } catch (RuntimeException ex) {
            return 0.0;
        }
    }

    private static BoundingBox boxAround(Location center, double radius, double halfHeight) {
        double r = Math.max(0.0, radius);
        double y = center.getY();
        return new BoundingBox(
                center.getX() - r, y - halfHeight, center.getZ() - r,
                center.getX() + r, y + halfHeight, center.getZ() + r);
    }
}
