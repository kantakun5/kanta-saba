package dev.fugu.combat;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.PlayerActionGuardSpi;
import dev.fugu.api.qol.ProtectedBlockQuerySpi;
import dev.fugu.api.qol.RespawnContext;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatPlayer;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

/**
 * B-243a QoL SPI bridge for FuguCombat (training dummies / necro minions, ATK06/ATK07
 * directional-reach ownership, in-combat and mage-bolt input guards, damage-retaliation
 * exposure).
 *
 * <p>Common provider contract: when the backing store is loaded successfully and the target
 * chunk is loaded, non-target / unsupported entities return {@code PROVEN_UNOWNED}; {@code
 * UNKNOWN} is returned only when the store is not loaded, the world/chunk is not loaded, or
 * the entity cannot be found in a loaded world. All reads are pure ({@code store.get(uuid)}
 * only; no {@code getOrCreate}/{@code mode()}/{@code ensureLoadout()}).
 *
 * <p>When the plugin config sets {@code enabled: false}, the plugin still registers this
 * bridge in an explicitly-disabled shape ({@link #isExplicitlyDisabled()} {@code true}, never
 * ready) so callers can distinguish a deliberate no-op from a missing registration.
 */
public final class CombatQolQueryBridge implements ProtectedBlockQuerySpi, PlayerActionGuardSpi {
    public static final String PROVIDER_ID = "fugu-combat-qol";
    public static final String PLUGIN_NAME = "FuguCombat";

    private final PlayerCombatStore store;
    private final SkillService skills;
    private final NecroMinionManager minionManager;
    private final CombatDamageListener damageListener;
    private final CombatModeService modeService;
    private final TrainingDummyService dummyService;
    private final boolean explicitlyDisabled;
    private final AtomicLong registrationGeneration = new AtomicLong(1L);

    public CombatQolQueryBridge(
            PlayerCombatStore store,
            SkillService skills,
            NecroMinionManager minionManager,
            CombatDamageListener damageListener,
            CombatModeService modeService,
            TrainingDummyService dummyService) {
        this(store, skills, minionManager, damageListener, modeService, dummyService, false);
    }

    CombatQolQueryBridge(
            PlayerCombatStore store,
            SkillService skills,
            NecroMinionManager minionManager,
            CombatDamageListener damageListener,
            CombatModeService modeService,
            TrainingDummyService dummyService,
            boolean explicitlyDisabled) {
        this.store = store;
        this.skills = skills;
        this.minionManager = minionManager;
        this.damageListener = damageListener;
        this.modeService = modeService;
        this.dummyService = dummyService;
        this.explicitlyDisabled = explicitlyDisabled;
    }

    /** Explicitly-disabled registration used when {@code enabled: false} in config. */
    static CombatQolQueryBridge explicitlyDisabled() {
        return new CombatQolQueryBridge(null, null, null, null, null, null, true);
    }

    /** Called by the plugin on every (re-)registration; generations never decrease. */
    public void markRegistered() {
        registrationGeneration.incrementAndGet();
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
        if (explicitlyDisabled) {
            return 0L;
        }
        return store == null ? 0L : Math.max(0L, store.loadGeneration());
    }

    @Override
    public boolean isReady() {
        return !explicitlyDisabled
                && store != null
                && store.isLoadedSuccessfully()
                && store.loadGeneration() > 0L;
    }

    @Override
    public boolean isExplicitlyDisabled() {
        return explicitlyDisabled;
    }

    @Override
    public BlockOwnershipQueryResult queryBlock(UUID worldId, int x, int y, int z) {
        if (explicitlyDisabled) {
            return BlockOwnershipQueryResult.provenUnowned("explicitly disabled");
        }
        if (!isReady()) {
            return BlockOwnershipQueryResult.unknown("store not loaded");
        }
        World world = worldById(worldId);
        if (world == null) {
            return BlockOwnershipQueryResult.unknown("world not loaded");
        }
        if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            return BlockOwnershipQueryResult.unknown("chunk not loaded");
        }
        // FuguCombat owns no persistent blocks; dummy/minion protection is entity-scoped.
        return BlockOwnershipQueryResult.provenUnowned("combat protects entities only");
    }

    @Override
    public BlockOwnershipQueryResult queryEntity(UUID worldId, UUID entityId) {
        if (explicitlyDisabled) {
            return BlockOwnershipQueryResult.provenUnowned("explicitly disabled");
        }
        if (!isReady()) {
            return BlockOwnershipQueryResult.unknown("store not loaded");
        }
        if (worldId == null || entityId == null) {
            return BlockOwnershipQueryResult.unknown("world or entity id missing");
        }
        Entity entity = entityById(entityId);
        if (entity == null) {
            return BlockOwnershipQueryResult.unknown("entity not found in loaded world");
        }
        World world = entity.getWorld();
        if (world == null
                || !world.isChunkLoaded(
                        entity.getLocation().getBlockX() >> 4, entity.getLocation().getBlockZ() >> 4)) {
            return BlockOwnershipQueryResult.unknown("entity chunk not loaded");
        }
        boolean owned = isDummyEntity(entity) || isMinionEntity(entity);
        return owned
                ? BlockOwnershipQueryResult.owned(PLUGIN_NAME, "training dummy or necro minion")
                : BlockOwnershipQueryResult.provenUnowned("not a dummy or minion");
    }

    @Override
    public ActionGuardDecision evaluateAction(UUID playerId, ActionKind actionKind, UUID worldId) {
        if (explicitlyDisabled) {
            return ActionGuardDecision.ALLOWED;
        }
        if (!isReady()) {
            return ActionGuardDecision.UNKNOWN;
        }
        if (playerId == null || actionKind == null) {
            return ActionGuardDecision.UNKNOWN;
        }
        CombatPlayer data = store.get(playerId);
        if (data != null && actionKind == ActionKind.ATTACK_THROUGH && hasDirectionalReach(data)) {
            return ActionGuardDecision.DENIED;
        }
        Player player = playerById(playerId);
        if (player != null) {
            if (actionKind == ActionKind.ATTACK_THROUGH && inCombat(player, data)) {
                return ActionGuardDecision.DENIED;
            }
            if ((actionKind == ActionKind.GENERIC_QOL || actionKind == ActionKind.ATTACK_THROUGH)
                    && damageListener != null
                    && damageListener.isMageBoltInput(player, null)) {
                return ActionGuardDecision.DENIED;
            }
        }
        return ActionGuardDecision.ALLOWED;
    }

    @Override
    public RespawnRightDecision evaluateRespawnRight(UUID playerId, RespawnContext context) {
        if (explicitlyDisabled) {
            return RespawnRightDecision.NOT_OVERRIDDEN;
        }
        if (!isReady()) {
            return RespawnRightDecision.UNKNOWN;
        }
        if (playerId == null) {
            return RespawnRightDecision.UNKNOWN;
        }
        return RespawnRightDecision.NOT_OVERRIDDEN;
    }

    @Override
    public RetaliationExposure inspectDamageRetaliation(UUID entityOrPlayerId) {
        if (explicitlyDisabled) {
            return RetaliationExposure.NONE;
        }
        if (!isReady()) {
            return RetaliationExposure.UNKNOWN;
        }
        if (entityOrPlayerId == null) {
            return RetaliationExposure.UNKNOWN;
        }
        boolean active = false;
        if (skills != null) {
            active |= skills.warriorExecutor().hasActiveCounter(entityOrPlayerId);
            active |= skills.warriorExecutor().hasActiveGuardReflect(entityOrPlayerId);
            NecromancerSkillExecutor necro = skills.necromancerExecutor();
            active |= necro.hasActiveWraithReflect(entityOrPlayerId);
            active |= necro.hasActiveEvolvedCurse(entityOrPlayerId);
        }
        if (minionManager != null) {
            active |= minionManager.hasActiveMinions(entityOrPlayerId);
        }
        return active ? RetaliationExposure.ACTIVE : RetaliationExposure.NONE;
    }

    private boolean inCombat(Player player, CombatPlayer data) {
        if (modeService != null) {
            return modeService.inCombat(player);
        }
        return data != null && data.mode() == CombatMode.COMBAT;
    }

    private static boolean hasDirectionalReach(CombatPlayer data) {
        return data.hasPassive("ATK06") || data.hasPassive("ATK07");
    }

    private boolean isDummyEntity(Entity entity) {
        if (dummyService != null) {
            return dummyService.isDummy(entity) || dummyService.isStudioDummy(entity);
        }
        return entity instanceof ArmorStand stand
                && (stand.getScoreboardTags().contains(TrainingDummyService.TAG_DUMMY)
                        || stand.getScoreboardTags().contains(TrainingDummyService.TAG_STUDIO_DUMMY));
    }

    private boolean isMinionEntity(Entity entity) {
        return minionManager != null && minionManager.isMinion(entity);
    }

    private static World worldById(UUID worldId) {
        if (worldId == null) {
            return null;
        }
        try {
            return Bukkit.getWorld(worldId);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static Entity entityById(UUID entityId) {
        try {
            return Bukkit.getEntity(entityId);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private static Player playerById(UUID playerId) {
        try {
            return Bukkit.getPlayer(playerId);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }
}
