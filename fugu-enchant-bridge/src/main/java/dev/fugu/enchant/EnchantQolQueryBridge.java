package dev.fugu.enchant;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.DurabilitySnapshot;
import dev.fugu.api.qol.EnchantDurabilityQuerySpi;
import dev.fugu.api.qol.MeleeDerivedReach;
import dev.fugu.api.qol.MendingMetricsSnapshot;
import dev.fugu.api.qol.OwnershipKind;
import dev.fugu.api.qol.PlayerActionGuardSpi;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import dev.fugu.api.qol.RespawnContext;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * The three QoL SPI contracts owned by FuguEnchantBridge (B-243a sections 1.4/2): placed-enchant
 * blocks + forging anvil/support, forge-busy action guard, and enchant durability queries
 * (per-slot inspection, melee derived reach with real sweeping/piercing values, thorns
 * reflection, mending metrics). Every method is a pure read and never returns {@code null}.
 */
public final class EnchantQolQueryBridge
        implements ProtectedBlockQuerySpi, PlayerActionGuardSpi, EnchantDurabilityQuerySpi {
    public static final String PROVIDER_ID = "fugu-enchant-bridge";
    public static final String PLUGIN_NAME = "FuguEnchantBridge";

    private final JavaPlugin plugin;
    private final EnchantBridgeConfig config;
    private final PlacedEnchantSnapshotListener placedSnapshots;
    private final dev.fugu.enchant.forge.ForgeSessionService forgeSessions;
    private final dev.fugu.enchant.forge.ForgeWorldStage forgeStage;
    private final MendingOpsStore mendingStore;
    private final AtomicLong registrationGeneration = new AtomicLong(1L);
    private final AtomicLong loadGeneration = new AtomicLong(0L);
    private final NamespacedKey fallingKey;
    private final NamespacedKey forgeDisplayKey;

    public EnchantQolQueryBridge(
            JavaPlugin plugin,
            EnchantBridgeConfig config,
            PlacedEnchantSnapshotListener placedSnapshots,
            dev.fugu.enchant.forge.ForgeSessionService forgeSessions,
            dev.fugu.enchant.forge.ForgeWorldStage forgeStage,
            MendingOpsStore mendingStore) {
        this.plugin = plugin;
        this.config = config;
        this.placedSnapshots = placedSnapshots;
        this.forgeSessions = forgeSessions;
        this.forgeStage = forgeStage;
        this.mendingStore = mendingStore;
        this.fallingKey = plugin == null ? null : new NamespacedKey(plugin, "placed_falling_item");
        this.forgeDisplayKey = plugin == null ? null : new NamespacedKey(plugin, "forge_stage_display");
        refreshLoadGeneration();
    }

    /** Bumps the registration generation (called after (re-)registration). */
    public void bumpRegistrationGeneration() {
        registrationGeneration.incrementAndGet();
    }

    /** Folds the placed-store generation into the monotonic SPI load generation. */
    public void refreshLoadGeneration() {
        long placed = placedSnapshots == null ? 0L : placedSnapshots.loadGeneration();
        loadGeneration.accumulateAndGet(placed, Math::max);
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public String pluginName() {
        return PLUGIN_NAME;
    }

    @Override
    public long registrationGeneration() {
        return registrationGeneration.get();
    }

    @Override
    public long loadGeneration() {
        refreshLoadGeneration();
        return loadGeneration.get();
    }

    @Override
    public boolean isExplicitlyDisabled() {
        // Distinguish an intentional enabled:false configuration from an unready store.
        return config != null && !config.enabled();
    }

    @Override
    public boolean isReady() {
        try {
            return config != null
                    && config.enabled()
                    && placedSnapshots != null
                    && placedSnapshots.isLoadedSuccessfully()
                    && placedSnapshots.loadGeneration() > 0
                    && mendingStore != null
                    && mendingStore.isHealthy();
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ---------------------------------------------------------- ProtectedBlockQuerySpi

    @Override
    public BlockOwnershipQueryResult queryBlock(UUID worldId, int x, int y, int z) {
        try {
            if (!isReady() || worldId == null) {
                return BlockOwnershipQueryResult.unknown("enchant bridge not ready");
            }
            World world = Bukkit.getWorld(worldId);
            if (world == null || !allChunksLoaded(world, x, y, z)) {
                return BlockOwnershipQueryResult.unknown("world or chunk not loaded");
            }
            Block block = world.getBlockAt(x, y, z);
            boolean owned =
                    placedSnapshots.isProtected(worldId, x, y, z)
                            || (forgeStage != null && forgeStage.isAnvilOrSupport(block))
                            || (forgeSessions != null && forgeSessions.isAnvilChargingOrActive(block));
            return owned
                    ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "enchant bridge protected cell")
                    : BlockOwnershipQueryResult.provenUnowned("enchant bridge not owner");
        } catch (RuntimeException e) {
            return BlockOwnershipQueryResult.unknown("query failed");
        }
    }

    @Override
    public BlockOwnershipQueryResult queryEntity(UUID worldId, UUID entityId) {
        try {
            if (!isReady() || worldId == null || entityId == null) {
                return BlockOwnershipQueryResult.unknown("enchant bridge not ready");
            }
            World world = Bukkit.getWorld(worldId);
            if (world == null) {
                return BlockOwnershipQueryResult.unknown("world not loaded");
            }
            Entity entity = Bukkit.getEntity(entityId);
            if (entity == null || !worldId.equals(entity.getWorld().getUID())) {
                return BlockOwnershipQueryResult.unknown("entity not found in world");
            }
            int cx = Math.floorDiv(entity.getLocation().getBlockX(), 16);
            int cz = Math.floorDiv(entity.getLocation().getBlockZ(), 16);
            if (!world.isChunkLoaded(cx, cz)) {
                return BlockOwnershipQueryResult.unknown("entity chunk not loaded");
            }
            var pdc = entity.getPersistentDataContainer();
            boolean owned =
                    (fallingKey != null && pdc.has(fallingKey, PersistentDataType.BYTE_ARRAY))
                            || (forgeDisplayKey != null && pdc.getKeys().contains(forgeDisplayKey));
            return owned
                    ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "enchant bridge managed entity")
                    : BlockOwnershipQueryResult.provenUnowned("enchant bridge not owner");
        } catch (RuntimeException e) {
            return BlockOwnershipQueryResult.unknown("query failed");
        }
    }

    private static boolean allChunksLoaded(World world, int x, int y, int z) {
        int[][] cells = {
            {x, y, z},
            {x + 1, y, z},
            {x - 1, y, z},
            {x, y + 1, z},
            {x, y - 1, z},
            {x, y, z + 1},
            {x, y, z - 1}
        };
        for (int[] cell : cells) {
            if (!world.isChunkLoaded(Math.floorDiv(cell[0], 16), Math.floorDiv(cell[2], 16))) {
                return false;
            }
        }
        return true;
    }

    // ---------------------------------------------------------- PlayerActionGuardSpi

    @Override
    public ActionGuardDecision evaluateAction(UUID playerId, ActionKind actionKind, UUID worldId) {
        try {
            if (playerId == null || !isReady()) {
                return ActionGuardDecision.UNKNOWN;
            }
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return ActionGuardDecision.UNKNOWN;
            }
            if (forgeSessions != null && forgeSessions.isForgeBusy(playerId)) {
                return ActionGuardDecision.DENIED;
            }
            return ActionGuardDecision.ALLOWED;
        } catch (RuntimeException e) {
            return ActionGuardDecision.UNKNOWN;
        }
    }

    @Override
    public RespawnRightDecision evaluateRespawnRight(UUID playerId, RespawnContext context) {
        if (playerId == null || context == null || !isReady()) {
            return RespawnRightDecision.UNKNOWN;
        }
        // The enchant bridge never overrides respawn destinations.
        return RespawnRightDecision.NOT_OVERRIDDEN;
    }

    @Override
    public RetaliationExposure inspectDamageRetaliation(UUID entityOrPlayerId) {
        try {
            if (entityOrPlayerId == null || !isReady()) {
                return RetaliationExposure.UNKNOWN;
            }
            Player player = Bukkit.getPlayer(entityOrPlayerId);
            if (player != null && player.isOnline()) {
                return hasThornsReflection(entityOrPlayerId) == RetaliationExposure.ACTIVE
                        ? RetaliationExposure.ACTIVE
                        : RetaliationExposure.NONE;
            }
            Entity entity = Bukkit.getEntity(entityOrPlayerId);
            return entity == null ? RetaliationExposure.UNKNOWN : RetaliationExposure.NONE;
        } catch (RuntimeException e) {
            return RetaliationExposure.UNKNOWN;
        }
    }

    // ---------------------------------------------------------- EnchantDurabilityQuerySpi

    @Override
    public DurabilitySnapshot inspectPlayerSlot(UUID playerId, int invSlot) {
        try {
            if (playerId == null || invSlot < 0 || invSlot > 40 || !isReady()) {
                return DurabilitySnapshot.unknown("enchant bridge not ready");
            }
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return DurabilitySnapshot.unknown("player offline");
            }
            ItemStack item = player.getInventory().getItem(invSlot);
            if (item == null || item.getType().isAir()) {
                return DurabilitySnapshot.unknown("empty slot");
            }
            int unbreakingSoft =
                    EnchantHands.soft(
                            EnchantLevels.level(item, Enchantment.UNBREAKING),
                            config.softCap(Enchantment.UNBREAKING));
            UnbreakingDurability.DurabilityInspection inspection =
                    UnbreakingDurability.inspectReadOnly(item, unbreakingSoft, plugin);
            if (!inspection.damageable()) {
                return DurabilitySnapshot.notDamageable("not damageable");
            }
            if (inspection.projectedDamage() < 0
                    || inspection.projectedMaxDamage() <= 0
                    || inspection.projectedDamage() > inspection.projectedMaxDamage()) {
                return DurabilitySnapshot.unknown("invalid durability projection");
            }
            return DurabilitySnapshot.known(
                    inspection.projectedDamage(), inspection.projectedMaxDamage(), "");
        } catch (RuntimeException e) {
            return DurabilitySnapshot.unknown("inspect failed");
        }
    }

    @Override
    public MeleeDerivedReach inspectMeleeDerivedReach(UUID attackerId) {
        try {
            if (attackerId == null || !isReady()) {
                return MeleeDerivedReach.unknown("enchant bridge not ready");
            }
            Player player = Bukkit.getPlayer(attackerId);
            if (player == null || !player.isOnline()) {
                return MeleeDerivedReach.unknown("player offline");
            }
            int sweepingSoft =
                    EnchantHands.mainOffProduct(
                            player,
                            Enchantment.SWEEPING_EDGE,
                            config.softCap(Enchantment.SWEEPING_EDGE));
            double sweepingRadius =
                    config.sweepingRadius(sweepingSoft, config.softCap(Enchantment.SWEEPING_EDGE));
            int piercingSoft =
                    EnchantHands.mainOffProduct(
                            player, Enchantment.PIERCING, config.softCap(Enchantment.PIERCING));
            double piercingMeters = config.piercingMeters(piercingSoft);
            int channelingSoft =
                    EnchantHands.mainOffProduct(
                            player, Enchantment.CHANNELING, config.softCap(Enchantment.CHANNELING));
            boolean channelingActive =
                    channelingSoft > 0
                            && player.getWorld() != null
                            && player.getWorld().isThundering();
            int windBurst =
                    EnchantHands.mainOffProduct(
                            player, Enchantment.WIND_BURST, config.softCap(Enchantment.WIND_BURST));
            return MeleeDerivedReach.known(
                    sweepingSoft, sweepingRadius, piercingSoft, piercingMeters, channelingActive, windBurst, "");
        } catch (RuntimeException e) {
            return MeleeDerivedReach.unknown("inspect failed");
        }
    }

    @Override
    public RetaliationExposure hasThornsReflection(UUID attackerId) {
        try {
            if (attackerId == null || !isReady()) {
                return RetaliationExposure.UNKNOWN;
            }
            Player player = Bukkit.getPlayer(attackerId);
            if (player == null || !player.isOnline()) {
                return RetaliationExposure.UNKNOWN;
            }
            // Armor 4 + offhand raw thorns levels (ArmorEnchantListener stays untouched).
            for (ItemStack armor : player.getInventory().getArmorContents()) {
                if (EnchantLevels.level(armor, Enchantment.THORNS) > 0) {
                    return RetaliationExposure.ACTIVE;
                }
            }
            if (EnchantLevels.level(player.getInventory().getItemInOffHand(), Enchantment.THORNS) > 0) {
                return RetaliationExposure.ACTIVE;
            }
            // Consumed-enchant store direct read (PDC read + in-memory cache only).
            if (ConsumedEnchantStore.level(player, Enchantment.THORNS) > 0) {
                return RetaliationExposure.ACTIVE;
            }
            return RetaliationExposure.NONE;
        } catch (RuntimeException e) {
            return RetaliationExposure.UNKNOWN;
        }
    }

    @Override
    public MendingMetricsSnapshot mendingMetrics() {
        try {
            return mendingStore == null ? MendingMetricsSnapshot.empty() : mendingStore.metrics();
        } catch (RuntimeException e) {
            return MendingMetricsSnapshot.empty();
        }
    }
}
