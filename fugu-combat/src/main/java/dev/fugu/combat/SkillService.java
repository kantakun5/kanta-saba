package dev.fugu.combat;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.api.combat.BossHitContext;
import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.CooldownMath;
import dev.fugu.combat.core.DamageMath;
import dev.fugu.combat.core.ElementType;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.HunterTiers;
import dev.fugu.combat.core.RuneEffectAggregator;
import dev.fugu.combat.core.RuneEffectAggregator.RuneModifiers;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.WeaponPowerMath;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Executes the Hunter skills and heavy attacks. */
public final class SkillService {
    private final JavaPlugin plugin;
    private final CombatConfig config;
    private final PlayerCombatStore store;
    private final SkillItemFactory itemFactory;
    private final CombatStatsService statsService;
    private final CooldownService cooldowns;
    private final SoulService souls;
    private final PassiveService passives;
    private final Map<UUID, HunterTiers.MarkState> marks = new ConcurrentHashMap<>();
    private final Map<UUID, BackstepState> backstepState = new ConcurrentHashMap<>();
    private final Map<UUID, Long> deadeyeBuffUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> deadeyeIcdUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> apexBuffUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> phantomChargeUntilMs = new ConcurrentHashMap<>();
    private final List<Trap> traps = new CopyOnWriteArrayList<>();
    private final List<Rain> rains = new CopyOnWriteArrayList<>();
    private final Map<Rain, Long> rainStrikeAt = new ConcurrentHashMap<>();
    private final Map<UUID, VulnerabilityState> vulnerabilities = new ConcurrentHashMap<>();
    private final Map<UUID, NextHitBuffState> nextHitBuffs = new ConcurrentHashMap<>();
    private final WarriorSkillExecutor warriorExecutor = new WarriorSkillExecutor(this);
    private final MageSkillExecutor mageExecutor = new MageSkillExecutor(this);
    private final AssassinSkillExecutor assassinExecutor = new AssassinSkillExecutor(this);
    private final PriestSkillExecutor priestExecutor = new PriestSkillExecutor(this);
    private final NecromancerSkillExecutor necromancerExecutor = new NecromancerSkillExecutor(this);
    private static final Set<Material> TELEPORT_HAZARDS =
            Set.of(
                    Material.LAVA,
                    Material.FIRE,
                    Material.SOUL_FIRE,
                    Material.MAGMA_BLOCK,
                    Material.CACTUS,
                    Material.SWEET_BERRY_BUSH,
                    Material.POWDER_SNOW,
                    Material.WITHER_ROSE);
    private final ThreadLocal<Integer> skillDamageDepth = ThreadLocal.withInitial(() -> 0);
    private CombatModeService modeService;
    private ElementalReactionService elementalReactions;
    private TrainingDummyService dummyService;
    private CombatMotionBroadcaster motionBroadcaster;
    private NecroMinionManager minionManager;
    private CombatTreeService treeService;
    private CombatTargetTracker targetTracker;
    private BukkitTask ticker;

    public SkillService(
            JavaPlugin plugin,
            CombatConfig config,
            PlayerCombatStore store,
            SkillItemFactory itemFactory,
            CombatStatsService statsService,
            CooldownService cooldowns,
            SoulService souls,
            PassiveService passives) {
        this.plugin = plugin;
        this.config = config;
        this.store = store;
        this.itemFactory = itemFactory;
        this.statsService = statsService;
        this.cooldowns = cooldowns;
        this.souls = souls;
        this.passives = passives;
    }

    public void setModeService(CombatModeService modeService) {
        this.modeService = modeService;
    }

    public void setElementalReactions(ElementalReactionService elementalReactions) {
        this.elementalReactions = elementalReactions;
    }

    public void setDummyService(TrainingDummyService dummyService) {
        this.dummyService = dummyService;
    }

    public void setMotionBroadcaster(CombatMotionBroadcaster motionBroadcaster) {
        this.motionBroadcaster = motionBroadcaster;
    }

    public void setMinionManager(NecroMinionManager minionManager) {
        this.minionManager = minionManager;
    }

    public void setTreeService(CombatTreeService treeService) {
        this.treeService = treeService;
    }

    public void setTargetTracker(CombatTargetTracker targetTracker) {
        this.targetTracker = targetTracker;
    }

    RuneModifiers activeModifiers(Player player) {
        return (treeService == null || player == null) ? null : treeService.activeModifiers(player);
    }

    JavaPlugin plugin() {
        return plugin;
    }

    CombatConfig config() {
        return config;
    }

    PlayerCombatStore store() {
        return store;
    }

    SoulService souls() {
        return souls;
    }

    CooldownService cooldowns() {
        return cooldowns;
    }

    PassiveService passives() {
        return passives;
    }

    TrainingDummyService dummyService() {
        return dummyService;
    }

    CombatStatsService statsService() {
        return statsService;
    }

    NecroMinionManager minionManager() {
        return minionManager;
    }

    WarriorSkillExecutor warriorExecutor() {
        return warriorExecutor;
    }

    MageSkillExecutor mageExecutor() {
        return mageExecutor;
    }

    AssassinSkillExecutor assassinExecutor() {
        return assassinExecutor;
    }

    PriestSkillExecutor priestExecutor() {
        return priestExecutor;
    }

    NecromancerSkillExecutor necromancerExecutor() {
        return necromancerExecutor;
    }

    public void start() {
        if (ticker != null) {
            return;
        }
        ticker = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 5L, 5L);
    }

    public void stop() {
        if (ticker != null) {
            ticker.cancel();
            ticker = null;
        }
        traps.clear();
        rains.clear();
        rainStrikeAt.clear();
        marks.clear();
        vulnerabilities.clear();
        nextHitBuffs.clear();
        backstepState.clear();
        deadeyeBuffUntilMs.clear();
        deadeyeIcdUntilMs.clear();
        apexBuffUntilMs.clear();
        phantomChargeUntilMs.clear();
        warriorExecutor.stop();
        mageExecutor.stop();
        assassinExecutor.stop();
        priestExecutor.stop();
        necromancerExecutor.stop();
        skillDamageDepth.remove();
    }

    public void clear(UUID playerId) {
        if (playerId == null) {
            return;
        }
        backstepState.remove(playerId);
        deadeyeBuffUntilMs.remove(playerId);
        deadeyeIcdUntilMs.remove(playerId);
        apexBuffUntilMs.remove(playerId);
        phantomChargeUntilMs.remove(playerId);
        nextHitBuffs.remove(playerId);
        warriorExecutor.clear(playerId);
        mageExecutor.clear(playerId);
        assassinExecutor.clear(playerId);
        priestExecutor.clear(playerId);
        necromancerExecutor.clear(playerId);
        if (minionManager != null) {
            minionManager.despawnAll(playerId);
        }
        if (plugin != null && plugin.getServer() != null) {
            Player online = plugin.getServer().getPlayer(playerId);
            if (online != null && online.isOnline()) {
                online.removePotionEffect(PotionEffectType.ABSORPTION);
            }
        }
    }

    public boolean castFromItem(Player player, ItemStack stack) {
        Optional<SkillItem> item = itemFactory.read(stack);
        return item.isPresent() && cast(player, item.get());
    }

    public boolean castFromSlot(Player player, int slot) {
        return castFromSlot(player, slot, true);
    }

    public boolean castFromSlot(Player player, int slot, boolean allowAutoCombatMode) {
        if (slot < 0 || slot >= 6) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("スロットは 1〜6", NamedTextColor.RED));
            return false;
        }
        CombatPlayer data = store.getOrCreate(player);
        data.ensureLoadout();
        String skillId = data.loadout().get(slot);
        if (skillId == null || skillId.isBlank()) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("そのスロットは空です", NamedTextColor.RED));
            return false;
        }
        Optional<SkillItem> resolved = statsService.resolveSlot(player, slot);
        if (resolved.isEmpty()) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("スキルを所持していません", NamedTextColor.RED));
            return false;
        }
        return cast(player, resolved.get(), allowAutoCombatMode);
    }

    public boolean cast(Player player, SkillItem item) {
        return cast(player, item, true);
    }

    public boolean cast(Player player, SkillItem item, boolean allowAutoCombatMode) {
        if (player == null || item == null) {
            return false;
        }
        CombatPlayer data = store.getOrCreate(player);
        if (data.job() == null || !data.job().implemented()) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("戦闘ジョブ未選択。/combat class で選択してください", NamedTextColor.RED));
            return false;
        }
        if (!allowAutoCombatMode && modeService != null && modeService.mode(player) != CombatMode.COMBAT) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("戦闘モード（G）に切り替えてください", NamedTextColor.RED));
            return false;
        }
        Optional<SkillDefinition> optional = CombatSkills.byId(item.skillId());
        if (optional.isEmpty()) {
            return false;
        }
        SkillDefinition definition = optional.get();
        if (!definition.jobId().equals(data.job().id())) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("この職のスキルではありません", NamedTextColor.RED));
            return false;
        }
        long remaining = cooldowns.remainingMillis(player.getUniqueId(), item.skillId());
        if (remaining > 0L) {
            ActionBarOutbox.show("FuguCombat", player,
                    Component.text(
                            definition.name()
                                    + " CD "
                                    + String.format(java.util.Locale.ROOT, "%.1fs", remaining / 1000.0),
                            NamedTextColor.RED));
            return false;
        }
        int cost = definition.soulCost();
        CombatStats stats = statsService.stats(player);
        RuneModifiers mods = activeModifiers(player);
        boolean hasPhantom = hasPhantomCharge(player);
        int effectiveCost = souls.effectiveCost(player, cost, stats);
        if (hasPhantom && effectiveCost > 0) {
            effectiveCost = (int) Math.ceil(effectiveCost * 0.5);
        }
        SoulService.SpendReceipt spendReceipt = null;
        if (effectiveCost > 0) {
            spendReceipt = souls.spendOrBloodMagicWithReceipt(player, effectiveCost);
            if (spendReceipt == null) {
                ActionBarOutbox.show("FuguCombat", player, Component.text("ソウルが足りません", NamedTextColor.RED));
                return false;
            }
        }
        if (modeService != null) {
            if (allowAutoCombatMode) {
                modeService.onSkillCast(player);
            } else {
                modeService.markCombat(player);
            }
        }
        List<Location> targetLocations =
                motionBroadcaster != null
                        ? resolveSkillTargetLocations(player, definition.id())
                        : List.of();
        if (!execute(player, definition, item, stats)) {
            if (spendReceipt != null) {
                souls.refundSpend(player, spendReceipt);
            }
            return false;
        }
        if (effectiveCost > 0 && hasPhantom) {
            consumePhantomCharge(player);
        }
        if (motionBroadcaster != null) {
            String motionId =
                    CombatMotionBroadcaster.motionIdForSkill(definition.id(), item.evolved());
            float speed =
                    CombatMotionBroadcaster.speedForCastSpeed(effectiveCastSpeed(player, stats));
            int hitstopFrames =
                    CombatMotionBroadcaster.hitstopFramesForSkill(definition.id(), item.evolved());
            if (!targetLocations.isEmpty()) {
                motionBroadcaster.broadcastPlayTargeted(
                        player, motionId, speed, hitstopFrames, targetLocations);
            } else {
                motionBroadcaster.broadcastPlay(player, motionId, speed, hitstopFrames);
            }
        }
        int barrageCd = passives.has(player, PassiveService.BARRAGE) ? 10 : 0;
        Set<String> activeJobRunes =
                data.job() == null ? Set.of() : data.equippedJobRunes(data.job());
        int extraCdMs = RuneEffectAggregator.extraSkillCdMillis(activeJobRunes, definition.id());
        long baseCdMs = Math.max(500L, definition.cooldownMillis() + Math.max(0, extraCdMs));
        int runeCdPct = mods == null ? 0 : mods.cooldownPct();
        cooldowns.mark(
                player.getUniqueId(),
                item.skillId(),
                baseCdMs,
                cap -> Math.min(cap, Math.max(0, stats.cooldownPercent(cap) + barrageCd + runeCdPct)));
        long reduction =
                tierCooldownReductionMillis(definition.id(), item.uniqueTier())
                        + (extraCdMs < 0 ? -extraCdMs : 0L);
        if (reduction > 0L) {
            cooldowns.reduce(player.getUniqueId(), item.skillId(), reduction);
        }
        try {
            AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH4_COMBAT_SKILL);
        } catch (Throwable ignored) {
            // guide is optional; never affect the primary action
        }
        return true;
    }

    public record HeavyAttackOutcome(int realHits, boolean hitAny) {}

    /** Executes a Hunter Heavy Attack (1.4x base, or 2.0x + small pierce on combo >= 2). */
    public boolean executeHeavyAttack(Player player, boolean comboEnhanced) {
        double bonusPct = passives.has(player, PassiveService.HEAVY_MASTER) ? 22.0 : 0.0;
        executeHeavyAttackWithHits(player, comboEnhanced, bonusPct);
        return true;
    }

    public int executeHeavyAttackWithHits(Player player, boolean comboEnhanced, double bonusDamagePercent) {
        return executeHeavyAttackWithOutcome(player, comboEnhanced, bonusDamagePercent).realHits();
    }

    public HeavyAttackOutcome executeHeavyAttackWithOutcome(
            Player player, boolean comboEnhanced, double bonusDamagePercent) {
        if (player == null) {
            return new HeavyAttackOutcome(0, false);
        }
        CombatPlayer data = store.getOrCreate(player);
        CombatJob job = data.job();
        HeavyAttackOutcome outcome = null;
        if (job != null) {
            outcome =
                    switch (job) {
                        case WARRIOR ->
                                warriorExecutor.warriorHeavy(
                                        player, comboEnhanced, bonusDamagePercent);
                        case MAGE ->
                                mageExecutor.mageHeavy(
                                        player, comboEnhanced, bonusDamagePercent);
                        case ASSASSIN ->
                                assassinExecutor.assassinHeavy(
                                        player, comboEnhanced, bonusDamagePercent);
                        case PRIEST ->
                                priestExecutor.priestHeavy(
                                        player, comboEnhanced, bonusDamagePercent);
                        case NECROMANCER ->
                                necromancerExecutor.necromancerHeavy(
                                        player, comboEnhanced, bonusDamagePercent);
                        case HUNTER -> null;
                    };
        }
        if (outcome == null) {
            outcome = executeHunterHeavyAttack(player, comboEnhanced, bonusDamagePercent);
        }
        if (outcome.realHits() > 0 || outcome.hitAny()) {
            CombatSkillVfxEffects.playComboHitAudio(
                    player,
                    player.getLocation(),
                    job,
                    comboEnhanced ? 2 : 1,
                    comboEnhanced,
                    false,
                    false,
                    false);
        }
        return outcome;
    }

    private HeavyAttackOutcome executeHunterHeavyAttack(
            Player player, boolean comboEnhanced, double bonusDamagePercent) {
        CombatStats stats = statsService.stats(player);
        double range = 20.0 + effectiveSkillRange(player, stats);
        LivingEntity primary = raycastEntity(player, range);
        Vector eyeDir = player.getEyeLocation().getDirection().normalize();
        Location eye = player.getEyeLocation();
        for (int i = 1; i <= 10; i++) {
            player.getWorld()
                    .spawnParticle(
                            comboEnhanced ? Particle.SWEEP_ATTACK : Particle.CRIT,
                            eye.clone().add(eyeDir.clone().multiply(i * 1.1)),
                            1,
                            0,
                            0,
                            0,
                            0);
        }
        player.playSound(
                player.getLocation(),
                comboEnhanced ? Sound.ENTITY_PLAYER_ATTACK_SWEEP : Sound.ITEM_CROSSBOW_SHOOT,
                1.0f,
                comboEnhanced ? 0.9f : 0.75f);
        if (primary == null) {
            ActionBarOutbox.show("FuguCombat", player,
                    Component.text(comboEnhanced ? "重撃（連携）！" : "重撃！", NamedTextColor.AQUA));
            return new HeavyAttackOutcome(0, false);
        }
        double base = WeaponPowerMath.weaponBase(player);
        double heavyScale = 1.0 + Math.max(-80.0, bonusDamagePercent) / 100.0;
        double multiplier = (comboEnhanced ? 2.0 : 1.4) * heavyScale;
        boolean primaryDummy = dummyService != null && dummyService.isDummy(primary);
        primary.setNoDamageTicks(0);
        boolean primaryRealHit = dealDirectCombatDamage(player, primary, base, multiplier, null, stats);
        int hits = primaryRealHit ? 1 : 0;
        boolean hitAny = primaryRealHit || primaryDummy;
        if (comboEnhanced) {
            double pierceRadius = Math.max(1.0, 2.5 + effectiveAoeBonus(player, stats));
            for (Entity entity :
                    primary.getWorld().getNearbyEntities(primary.getLocation(), pierceRadius, pierceRadius, pierceRadius)) {
                if (!isHostileTarget(player, entity) || entity.equals(primary)) {
                    continue;
                }
                LivingEntity living = (LivingEntity) entity;
                boolean isDummy = dummyService != null && dummyService.isDummy(living);
                living.setNoDamageTicks(0);
                boolean realHit = dealDirectCombatDamage(player, living, base, 1.5 * heavyScale, null, stats);
                if (realHit) {
                    hits++;
                }
                if (realHit || isDummy) {
                    hitAny = true;
                }
            }
        }
        ActionBarOutbox.show("FuguCombat", player,
                Component.text(comboEnhanced ? "連携重撃（貫通）！" : "重撃！", NamedTextColor.GOLD));
        return new HeavyAttackOutcome(hits, hitAny);
    }

    private boolean execute(Player player, SkillDefinition definition, SkillItem item, CombatStats stats) {
        boolean ok = switch (definition.jobId()) {
            case "warrior" -> warriorExecutor.execute(player, definition, item, stats);
            case "mage" -> mageExecutor.execute(player, definition, item, stats);
            case "assassin" -> assassinExecutor.execute(player, definition, item, stats);
            case "priest" -> priestExecutor.execute(player, definition, item, stats);
            case "necromancer" -> necromancerExecutor.execute(player, definition, item, stats);
            default -> switch (definition.id()) {
                case HunterSkills.RAPID -> rapid(player, item, stats);
                case HunterSkills.TRAP -> trap(player, item);
                case HunterSkills.MARK -> mark(player, item, stats);
                case HunterSkills.BACKSTEP -> backstep(player, item);
                case HunterSkills.RAIN -> rain(player, item, stats);
                case HunterSkills.NET -> net(player, item, stats);
                case HunterSkills.BLAST -> blast(player, item, stats);
                case HunterSkills.ULT -> ult(player, item, stats);
                default -> false;
            };
        };
        if (ok && !HunterSkills.RAPID.equals(definition.id())) {
            CombatSkillVfxEffects.playSkillSignature(plugin, player, definition.id(), item.evolved());
        }
        return ok;
    }

    private static final double VFX_TARGET_LOOKUP_RANGE = 24.0;
    private static final double VFX_GROUND_AIM_RANGE = 16.0;
    private static final double VFX_CHAIN_JUMP_RANGE = 8.0;
    private static final int VFX_CHAIN_EXTRA_HOPS = 3;

    static List<Location> resolveSkillTargetLocations(Player player, String skillId) {
        if (player == null || skillId == null || skillId.isBlank() || isSelfOnlySkill(skillId)) {
            return List.of();
        }
        try {
            if (!player.isOnline() || player.isDead()) {
                return List.of();
            }
            World world = player.getWorld();
            Location eye = player.getEyeLocation();
            if (world == null || eye == null) {
                return List.of();
            }
            Vector rawDir = eye.getDirection();
            if (rawDir == null) {
                return List.of();
            }
            double dirLenSq = rawDir.lengthSquared();
            if (!Double.isFinite(dirLenSq) || dirLenSq < 1.0e-6) {
                return List.of();
            }
            Vector dir = rawDir.clone().normalize();
            LivingEntity primary =
                    findPrimaryVfxTarget(player, world, eye, dir, VFX_TARGET_LOOKUP_RANGE);
            if (primary != null) {
                Location primaryChest = targetChestLocation(primary);
                if (primaryChest != null) {
                    if (CombatSkills.MAGE_CHAIN_LIGHTNING.equals(skillId)) {
                        return resolveChainTargetLocations(player, world, primary, primaryChest);
                    }
                    return List.of(primaryChest);
                }
            }
            if (isGroundAimSkill(skillId)) {
                Location groundAim = findGroundAimLocation(world, eye, dir, VFX_GROUND_AIM_RANGE);
                if (groundAim != null) {
                    return List.of(groundAim);
                }
            }
            return List.of();
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    private static LivingEntity findPrimaryVfxTarget(
            Player player, World world, Location eye, Vector dir, double maxRange) {
        try {
            RayTraceResult result =
                    world.rayTraceEntities(
                            eye, dir, maxRange, 0.75, entity -> isValidTargetForVfx(player, entity));
            if (result != null && result.getHitEntity() instanceof LivingEntity living) {
                if (isValidTargetForVfx(player, living)) {
                    return living;
                }
            }
        } catch (RuntimeException ignored) {
            // Fall back to cone lookup when rayTraceEntities is unavailable in unit stubs.
        }
        try {
            var nearby = world.getNearbyEntities(eye, maxRange, maxRange, maxRange);
            if (nearby == null) {
                return null;
            }
            Vector eyeVec = eye.toVector();
            LivingEntity best = null;
            double bestPerpSq = Double.POSITIVE_INFINITY;
            double bestDist = Double.POSITIVE_INFINITY;
            for (Entity entity : nearby) {
                if (!isValidTargetForVfx(player, entity)) {
                    continue;
                }
                LivingEntity living = (LivingEntity) entity;
                Location chest = targetChestLocation(living);
                if (chest == null) {
                    continue;
                }
                Vector to = chest.toVector().subtract(eyeVec);
                double distSq = to.lengthSquared();
                if (!Double.isFinite(distSq) || distSq < 1.0e-6 || distSq > maxRange * maxRange) {
                    continue;
                }
                double dist = Math.sqrt(distSq);
                double proj = to.dot(dir);
                if (proj <= 0.0) {
                    continue;
                }
                double cosAngle = proj / dist;
                if (cosAngle < 0.965) {
                    continue;
                }
                double perpSq = Math.max(0.0, distSq - proj * proj);
                if (perpSq > 2.25) {
                    continue;
                }
                if (perpSq < bestPerpSq - 1.0e-4
                        || (Math.abs(perpSq - bestPerpSq) <= 1.0e-4 && dist < bestDist)) {
                    bestPerpSq = perpSq;
                    bestDist = dist;
                    best = living;
                }
            }
            return best;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static List<Location> resolveChainTargetLocations(
            Player player, World world, LivingEntity primary, Location primaryChest) {
        List<Location> locations = new ArrayList<>(1 + VFX_CHAIN_EXTRA_HOPS);
        List<LivingEntity> visited = new ArrayList<>(1 + VFX_CHAIN_EXTRA_HOPS);
        locations.add(primaryChest);
        visited.add(primary);
        LivingEntity current = primary;
        double maxJumpSq = VFX_CHAIN_JUMP_RANGE * VFX_CHAIN_JUMP_RANGE;
        for (int hop = 0; hop < VFX_CHAIN_EXTRA_HOPS; hop++) {
            Location anchor;
            try {
                anchor = current.getLocation();
            } catch (RuntimeException ignored) {
                break;
            }
            if (anchor == null) {
                break;
            }
            java.util.Collection<Entity> nearby;
            try {
                nearby =
                        world.getNearbyEntities(
                                anchor,
                                VFX_CHAIN_JUMP_RANGE,
                                VFX_CHAIN_JUMP_RANGE,
                                VFX_CHAIN_JUMP_RANGE);
            } catch (RuntimeException ignored) {
                break;
            }
            if (nearby == null || nearby.isEmpty()) {
                break;
            }
            LivingEntity next = null;
            Location nextChest = null;
            double bestDistSq = maxJumpSq;
            for (Entity entity : nearby) {
                if (!isValidTargetForVfx(player, entity)) {
                    continue;
                }
                LivingEntity candidate = (LivingEntity) entity;
                if (containsEntity(visited, candidate)) {
                    continue;
                }
                Location candLoc;
                try {
                    candLoc = candidate.getLocation();
                } catch (RuntimeException ignored) {
                    continue;
                }
                if (candLoc == null
                        || candLoc.getWorld() == null
                        || !world.equals(candLoc.getWorld())) {
                    continue;
                }
                double dSq = candLoc.distanceSquared(anchor);
                if (!Double.isFinite(dSq) || dSq > bestDistSq) {
                    continue;
                }
                Location chest = targetChestLocation(candidate);
                if (chest == null) {
                    continue;
                }
                bestDistSq = dSq;
                next = candidate;
                nextChest = chest;
            }
            if (next == null || nextChest == null) {
                break;
            }
            visited.add(next);
            locations.add(nextChest);
            current = next;
        }
        return List.copyOf(locations);
    }

    private static Location findGroundAimLocation(
            World world, Location eye, Vector dir, double maxRange) {
        try {
            RayTraceResult blockHit =
                    world.rayTraceBlocks(eye, dir, maxRange, FluidCollisionMode.NEVER, true);
            if (blockHit == null) {
                return null;
            }
            Vector hitPos = blockHit.getHitPosition();
            if (hitPos != null
                    && Double.isFinite(hitPos.getX())
                    && Double.isFinite(hitPos.getY())
                    && Double.isFinite(hitPos.getZ())) {
                return hitPos.toLocation(world);
            }
            Block hitBlock = blockHit.getHitBlock();
            if (hitBlock != null && hitBlock.getLocation() != null) {
                Location loc = hitBlock.getLocation().add(0.5, 1.0, 0.5);
                if (Double.isFinite(loc.getX())
                        && Double.isFinite(loc.getY())
                        && Double.isFinite(loc.getZ())) {
                    return loc;
                }
            }
            return null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static Location targetChestLocation(LivingEntity target) {
        try {
            Location base = target.getLocation();
            if (base == null || base.getWorld() == null) {
                return null;
            }
            if (!Double.isFinite(base.getX())
                    || !Double.isFinite(base.getY())
                    || !Double.isFinite(base.getZ())) {
                return null;
            }
            double height = target.getHeight();
            double yOffset = (Double.isFinite(height) && height > 0.0) ? height * 0.55 : 0.0;
            return base.clone().add(0.0, yOffset, 0.0);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static boolean isValidTargetForVfx(Player caster, Entity entity) {
        if (!(entity instanceof LivingEntity living) || entity == caster || entity instanceof Player) {
            return false;
        }
        try {
            if (living.isDead() || !living.isValid() || living.isInvulnerable()) {
                return false;
            }
            Set<String> tags = living.getScoreboardTags();
            if (tags != null && tags.contains(NecroMinionManager.TAG_MINION)) {
                return false;
            }
            if (PetTargetGuard.isProtectedPet(living)) {
                return false;
            }
            if (living instanceof ArmorStand) {
                return tags != null
                        && (tags.contains(TrainingDummyService.TAG_DUMMY)
                                || tags.contains(TrainingDummyService.TAG_STUDIO_DUMMY));
            }
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static boolean containsEntity(List<LivingEntity> visited, LivingEntity candidate) {
        UUID candId = null;
        try {
            candId = candidate.getUniqueId();
        } catch (RuntimeException ignored) {
            // Ignore stub errors; fall back to identity comparison.
        }
        for (LivingEntity existing : visited) {
            if (existing == candidate) {
                return true;
            }
            if (candId != null) {
                try {
                    if (Objects.equals(candId, existing.getUniqueId())) {
                        return true;
                    }
                } catch (RuntimeException ignored) {
                    // Ignore stub errors.
                }
            }
        }
        return false;
    }

    private static boolean isSelfOnlySkill(String skillId) {
        return switch (skillId) {
            case HunterSkills.BACKSTEP,
                    HunterSkills.TRAP,
                    CombatSkills.WARRIOR_GUARD,
                    CombatSkills.WARRIOR_WARCRY,
                    CombatSkills.MAGE_SANCTUARY,
                    CombatSkills.MAGE_BLINK,
                    CombatSkills.ASSASSIN_SMOKE,
                    CombatSkills.PRIEST_HEAL,
                    CombatSkills.PRIEST_AEGIS,
                    CombatSkills.PRIEST_BLESSING,
                    CombatSkills.NECROMANCER_WRAITH_ARMOR -> true;
            default -> false;
        };
    }

    private static boolean isGroundAimSkill(String skillId) {
        return switch (skillId) {
            case HunterSkills.RAIN,
                    HunterSkills.BLAST,
                    CombatSkills.MAGE_FIREBALL,
                    CombatSkills.MAGE_GRAVITY,
                    CombatSkills.MAGE_ULT,
                    CombatSkills.PRIEST_SMITE,
                    CombatSkills.PRIEST_ULT,
                    CombatSkills.NECROMANCER_BONE_PRISON,
                    CombatSkills.NECROMANCER_CURSE,
                    CombatSkills.NECROMANCER_CORPSE_BURST,
                    CombatSkills.NECROMANCER_ULT -> true;
            default -> false;
        };
    }

    private boolean rapid(Player player, SkillItem item, CombatStats stats) {
        double range = 24.0 + effectiveSkillRange(player, stats);
        LivingEntity target = raycastEntity(player, range);
        World castWorld = player.getWorld();
        double base = WeaponPowerMath.weaponBase(player);
        int shots = item.evolved() ? 5 : 3;
        long stepTicks = Math.max(1L, CooldownMath.scaleTicks(2L, effectiveCastSpeed(player, stats)));
        for (int i = 0; i < shots; i++) {
            int index = i;
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (!player.isOnline()
                                        || player.isDead()
                                        || castWorld == null
                                        || !castWorld.equals(player.getWorld())) {
                                    return;
                                }
                                CombatSkillVfxEffects.playRapidShot(
                                        player, target, index, shots, item.evolved());
                                if (target == null
                                        || !target.isValid()
                                        || target.isDead()
                                        || !castWorld.equals(target.getWorld())) {
                                    return;
                                }
                                double multiplier = 0.6;
                                if (index == 2 && item.uniqueTier() >= 1) {
                                    multiplier += item.uniqueTier() >= 3 ? 0.4 : 0.2;
                                }
                                if (index == 4 && item.evolved()) {
                                    multiplier += 0.25;
                                }
                                target.setNoDamageTicks(0);
                                damageSkill(player, target, base, multiplier, item, stats);
                                if (index == 2 && item.uniqueTier() >= 2) {
                                    applyMark(target, 10_000L, 0, false);
                                }
                            },
                            i * stepTicks);
        }
        return true;
    }

    private boolean trap(Player player, SkillItem item) {
        long active =
                traps.stream().filter(t -> t.owner().equals(player.getUniqueId())).count();
        int limit = item.uniqueTier() >= 1 ? 2 : 1;
        if (active >= limit) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("罠はこれ以上置けません", NamedTextColor.RED));
            return false;
        }
        Location at = player.getLocation().clone();
        traps.add(new Trap(player.getUniqueId(), at, System.currentTimeMillis() + 10_000L, item));
        player.getWorld().spawnParticle(Particle.CRIT, at.clone().add(0, 0.2, 0), 12, 0.4, 0.1, 0.4, 0);
        player.playSound(at, Sound.BLOCK_TRIPWIRE_CLICK_ON, 1.0f, 0.8f);
        ActionBarOutbox.show("FuguCombat", player, Component.text("罠を設置した", NamedTextColor.GREEN));
        return true;
    }

    private boolean mark(Player player, SkillItem item, CombatStats stats) {
        double range = 24.0 + effectiveSkillRange(player, stats);
        LivingEntity target = raycastEntity(player, range);
        if (target == null) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("対象がいません", NamedTextColor.RED));
            return false;
        }
        int tier = item.uniqueTier();
        boolean evolved = item.evolved();
        long duration = evolved ? 15_000L : 10_000L;
        applyMark(target, duration, tier, evolved);
        double aoeBonus = effectiveAoeBonus(player, stats);
        if (evolved) {
            double radius = (tier >= 2 ? 8.0 : 5.0) + aoeBonus;
            for (Entity entity :
                    target.getWorld().getNearbyEntities(target.getLocation(), radius, radius, radius)) {
                if (isHostileTarget(player, entity)) {
                    applyMark((LivingEntity) entity, duration, tier, true);
                }
            }
        } else if (tier >= 2) {
            double radius = 5.0 + aoeBonus;
            for (Entity entity : target.getWorld().getNearbyEntities(target.getLocation(), radius, radius, radius)) {
                if (isHostileTarget(player, entity)) {
                    applyMark((LivingEntity) entity, duration, tier, false);
                }
            }
        }
        boolean isDummy = dummyService != null && dummyService.isDummy(target);
        double elemDmgPct =
                stats.elementDamagePercent()
                        + (passives.has(player, PassiveService.BERSERK) ? 18.0 : 0.0);
        triggerElementalReaction(
                player,
                target,
                ElementType.DARK,
                WeaponPowerMath.weaponBase(player),
                elemDmgPct,
                isDummy);
        player.playSound(player.getLocation(), Sound.ENTITY_ARROW_HIT_PLAYER, 1.0f, 1.4f);
        ActionBarOutbox.show("FuguCombat", player, Component.text("狩人の印を付けた", NamedTextColor.GOLD));
        return true;
    }

    private boolean backstep(Player player, SkillItem item) {
        Vector backward =
                player.getLocation().getDirection().setY(0).normalize().multiply(-1.1).setY(0.25);
        player.setVelocity(backward);
        int charges =
                item.evolved()
                        ? HunterTiers.evolvedBackstepCharges(item.uniqueTier())
                        : HunterTiers.backstepCharges(item.uniqueTier());
        backstepState.put(
                player.getUniqueId(),
                new BackstepState(
                        System.currentTimeMillis() + 5_000L,
                        charges,
                        HunterTiers.backstepBonusPercent(item.uniqueTier())));
        player.getWorld().spawnParticle(Particle.CLOUD, player.getLocation(), 12, 0.3, 0.1, 0.3, 0.02);
        player.playSound(player.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 0.6f, 1.4f);
        ActionBarOutbox.show("FuguCombat", player, Component.text("バックステップ", NamedTextColor.AQUA));
        return true;
    }

    private boolean rain(Player player, SkillItem item, CombatStats stats) {
        Location center = player.getLocation().clone();
        int targetDist = Math.min(64, 20 + (int) Math.round(effectiveSkillRange(player, stats)));
        var targetBlock = player.getTargetBlockExact(targetDist);
        if (targetBlock != null) {
            center = targetBlock.getLocation().add(0.5, 1.0, 0.5);
        }
        double baseRadius = item.evolved() ? 4.5 : 3.0;
        long baseDuration = item.evolved() ? 6_000L : 4_000L;
        double radius = HunterTiers.rainRadius(baseRadius, item.uniqueTier()) + effectiveAoeBonus(player, stats);
        rains.add(
                new Rain(
                        player.getUniqueId(),
                        center,
                        System.currentTimeMillis()
                                + HunterTiers.rainDurationMillis(
                                        baseDuration, item.uniqueTier()),
                        radius,
                        item));
        player.playSound(center, Sound.ENTITY_ARROW_SHOOT, 1.0f, 0.7f);
        ActionBarOutbox.show("FuguCombat", player,
                Component.text(item.evolved() ? "雷嵐" : "ボルトの雨", NamedTextColor.GREEN));
        return true;
    }

    private boolean net(Player player, SkillItem item, CombatStats stats) {
        boolean hit = netCast(player, item, stats, false);
        if (!hit) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("対象がいません", NamedTextColor.RED));
            return false;
        }
        if (item.uniqueTier() >= 3) {
            World castWorld = player.getWorld();
            long delay = CooldownMath.scaleTicks(8L, effectiveCastSpeed(player, stats));
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (player.isOnline() && !player.isDead() && player.getWorld().equals(castWorld)) {
                                    netCast(player, item, stats, true);
                                }
                            },
                            delay);
        }
        return true;
    }

    private boolean netCast(Player player, SkillItem item, CombatStats stats, boolean secondary) {
        int tier = item.uniqueTier();
        boolean evolved = item.evolved();
        boolean trapper = passives.has(player, PassiveService.TRAPPER);
        double range = HunterTiers.netRange(tier) + effectiveSkillRange(player, stats) + (evolved ? 2.5 : 0.0);
        double verticalRange = evolved ? 5.0 : 4.0;
        double dotThreshold = evolved ? 0.25 : 0.5;
        double trapperMult = trapper ? 1.2 : 1.0;
        Vector direction = player.getLocation().getDirection().setY(0);
        if (direction.lengthSquared() < 1.0e-6) {
            direction = new Vector(0, 0, 1);
        } else {
            direction.normalize();
        }
        double base = WeaponPowerMath.weaponBase(player);
        int hits = 0;
        for (Entity entity :
                player.getWorld().getNearbyEntities(player.getLocation(), range, verticalRange, range)) {
            if (!isHostileTarget(player, entity)) {
                continue;
            }
            LivingEntity living = (LivingEntity) entity;
            Vector to = living.getLocation().toVector().subtract(player.getLocation().toVector());
            Vector flat = to.clone().setY(0);
            if (flat.length() > range) {
                continue;
            }
            if (flat.lengthSquared() >= 0.01 && flat.normalize().dot(direction) < dotThreshold) {
                continue;
            }
            if (secondary) {
                living.setNoDamageTicks(0);
            }
            damageSkill(player, living, base, 0.4 * trapperMult, item, stats);
            if (evolved && living.isValid() && !living.isDead()) {
                living.setNoDamageTicks(0);
                damageSkill(player, living, base, 0.9 * trapperMult, item, stats);
                living.getWorld()
                        .spawnParticle(
                                Particle.ELECTRIC_SPARK,
                                living.getLocation().add(0, 1.0, 0),
                                10,
                                0.3,
                                0.4,
                                0.3,
                                0.05);
            }
            applyNetControl(living, tier, evolved, trapper);
            hits++;
        }
        if (hits > 0) {
            player.getWorld()
                    .spawnParticle(
                            evolved ? Particle.ELECTRIC_SPARK : Particle.CRIT,
                            player.getLocation().add(0, 1, 0),
                            16,
                            1.2,
                            0.8,
                            1.2,
                            0.05);
            player.playSound(
                    player.getLocation(),
                    evolved ? Sound.ENTITY_LIGHTNING_BOLT_THUNDER : Sound.BLOCK_TRIPWIRE_CLICK_ON,
                    evolved ? 0.5f : 1.0f,
                    evolved ? 1.6f : 1.3f);
        }
        return hits > 0;
    }

    private void applyNetControl(LivingEntity victim, int tier, boolean evolved, boolean trapper) {
        double mult = (evolved ? 1.4 : 1.0) * (trapper ? 1.2 : 1.0);
        int rootTicks = Math.max(1, (int) Math.round(HunterTiers.netRootTicks(tier) * mult));
        victim.addPotionEffect(
                new PotionEffect(PotionEffectType.SLOWNESS, rootTicks, 100, false, true, true));
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (victim.isValid() && !victim.isDead()) {
                                victim.addPotionEffect(
                                        new PotionEffect(
                                                PotionEffectType.SLOWNESS,
                                                80,
                                                2,
                                                false,
                                                true,
                                                true));
                            }
                        },
                        rootTicks);
    }

    private boolean blast(Player player, SkillItem item, CombatStats stats) {
        double rayRange = 20.0 + effectiveSkillRange(player, stats);
        LivingEntity target = raycastEntity(player, rayRange);
        if (target == null) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("対象がいません", NamedTextColor.RED));
            return false;
        }
        int tier = item.uniqueTier();
        boolean evolved = item.evolved();
        double radius = HunterTiers.blastRadius(tier) + effectiveAoeBonus(player, stats);
        boolean burn = evolved || HunterTiers.blastBurns(tier);
        int fireTicks = evolved ? 100 : 60;
        double base = WeaponPowerMath.weaponBase(player);
        Location center = target.getLocation().clone();
        damageSkill(player, target, base, 1.6, item, stats);
        if (burn && (dummyService == null || !dummyService.isDummy(target))) {
            target.setFireTicks(Math.max(target.getFireTicks(), fireTicks));
        }
        blastArea(player, center, item, stats, base, 0.8, radius, burn, fireTicks, target, false);
        if (evolved || HunterTiers.blastDouble(tier)) {
            double secondMult = evolved ? 0.85 : 0.6;
            World centerWorld = center.getWorld();
            long delay = CooldownMath.scaleTicks(10L, effectiveCastSpeed(player, stats));
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (!player.isOnline()
                                        || player.isDead()
                                        || centerWorld == null
                                        || !player.getWorld().equals(centerWorld)) {
                                    return;
                                }
                                blastArea(
                                        player, center, item, stats, base, secondMult, radius, burn, fireTicks, null, true);
                                center.getWorld()
                                        .spawnParticle(
                                                Particle.EXPLOSION, center, 4, 0.5, 0.5, 0.5, 0);
                                if (evolved) {
                                    center.getWorld()
                                            .spawnParticle(
                                                    Particle.FLAME,
                                                    center,
                                                    24,
                                                    radius * 0.45,
                                                    0.5,
                                                    radius * 0.45,
                                                    0.04);
                                }
                                center.getWorld()
                                        .playSound(
                                                center,
                                                Sound.ENTITY_GENERIC_EXPLODE,
                                                0.8f,
                                                1.2f);
                            },
                            delay);
        }
        center.getWorld().spawnParticle(Particle.EXPLOSION, center, 6, 0.6, 0.6, 0.6, 0);
        if (evolved) {
            center.getWorld().spawnParticle(Particle.FLAME, center, 20, radius * 0.4, 0.5, radius * 0.4, 0.04);
        }
        center.getWorld().playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 1.0f, 1.0f);
        return true;
    }

    private void blastArea(
            Player player,
            Location center,
            SkillItem item,
            CombatStats stats,
            double base,
            double multiplier,
            double radius,
            boolean burn,
            int fireTicks,
            LivingEntity exclude,
            boolean resetInvulnerability) {
        for (Entity entity :
                center.getWorld().getNearbyEntities(center, radius, radius, radius)) {
            if (!isHostileTarget(player, entity) || entity.equals(exclude)) {
                continue;
            }
            LivingEntity living = (LivingEntity) entity;
            if (resetInvulnerability) {
                living.setNoDamageTicks(0);
            }
            damageSkill(player, living, base, multiplier, item, stats);
            if (burn && (dummyService == null || !dummyService.isDummy(living))) {
                living.setFireTicks(Math.max(living.getFireTicks(), fireTicks));
            }
        }
    }

    private boolean ult(Player player, SkillItem item, CombatStats stats) {
        if (passives.has(player, PassiveService.KS_APEX)) {
            apexBuffUntilMs.put(player.getUniqueId(), System.currentTimeMillis() + 6_000L);
            AttributeInstance maxHpAttr = player.getAttribute(Attribute.MAX_HEALTH);
            double maxHp = maxHpAttr == null ? 20.0 : Math.max(1.0, maxHpAttr.getValue());
            double heal = maxHp * 0.15;
            if (!player.isDead() && player.getHealth() > 0.0) {
                player.setHealth(Math.min(maxHp, player.getHealth() + heal));
            }
        }
        int tier = item.uniqueTier();
        int range = (int) Math.round(HunterTiers.ultRange(20.0, tier) + effectiveSkillRange(player, stats));
        Location origin = player.getLocation().clone();
        Vector direction = origin.getDirection().setY(0);
        if (direction.lengthSquared() < 1.0e-6) {
            direction = new Vector(0, 0, 1);
        } else {
            direction.normalize();
        }
        double base = WeaponPowerMath.weaponBase(player);
        int castSpeed = effectiveCastSpeed(player, stats);

        if (!item.evolved()) {
            long step = CooldownMath.scaleTicks(3L, castSpeed);
            int[] total = {ultWave(player, item, stats, base, 0.85, origin, direction, range, false)};
            Vector finalDir = direction;
            for (int wave = 1; wave <= 2; wave++) {
                plugin.getServer()
                        .getScheduler()
                        .runTaskLater(
                                plugin,
                                () -> {
                                    if (player.isOnline() && !player.isDead()) {
                                        total[0] +=
                                                ultWave(
                                                        player,
                                                        item,
                                                        stats,
                                                        base,
                                                        0.85,
                                                        origin,
                                                        finalDir,
                                                        range,
                                                        false);
                                    }
                                },
                                wave * step);
            }
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (!player.isOnline()) {
                                    return;
                                }
                                long reduction =
                                        HunterTiers.ultCooldownReductionMillis(tier, total[0]);
                                if (reduction > 0L) {
                                    cooldowns.reduce(
                                            player.getUniqueId(), HunterSkills.ULT, reduction);
                                }
                            },
                            2 * step + 1L);
            player.playSound(origin, Sound.ENTITY_FIREWORK_ROCKET_BLAST, 1.0f, 0.8f);
            ActionBarOutbox.show("FuguCombat", player, Component.text("百獣の斉射！", NamedTextColor.GOLD));
            return true;
        }

        long step = CooldownMath.scaleTicks(10L, castSpeed);
        int[] total = {ultWave(player, item, stats, base, 1.10, origin, direction, range, false)};
        Vector finalDir = direction;
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (player.isOnline() && !player.isDead()) {
                                total[0] +=
                                        ultWave(
                                                player,
                                                item,
                                                stats,
                                                base,
                                                1.10,
                                                origin,
                                                finalDir,
                                                range,
                                                false);
                            }
                        },
                        step);
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (player.isOnline() && !player.isDead()) {
                                total[0] +=
                                        ultWave(
                                                player,
                                                item,
                                                stats,
                                                base,
                                                1.10,
                                                origin,
                                                finalDir,
                                                range,
                                                tier >= 3);
                            }
                        },
                        2 * step);
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            long reduction =
                                    HunterTiers.ultCooldownReductionMillis(tier, total[0]);
                            if (reduction > 0L) {
                                cooldowns.reduce(
                                        player.getUniqueId(), HunterSkills.ULT, reduction);
                            }
                        },
                        2 * step + 2L);
        player.playSound(origin, Sound.ENTITY_FIREWORK_ROCKET_BLAST, 1.0f, 0.8f);
        ActionBarOutbox.show("FuguCombat", player, Component.text("百獣の王！", NamedTextColor.GOLD));
        return true;
    }

    private int ultWave(
            Player player,
            SkillItem item,
            CombatStats stats,
            double base,
            double waveMultiplier,
            Location origin,
            Vector direction,
            int range,
            boolean allDirections) {
        World world = origin.getWorld();
        if (world == null || !player.isOnline() || !player.getWorld().equals(world)) {
            return 0;
        }
        for (int i = 1; i <= range; i++) {
            world.spawnParticle(
                    Particle.ELECTRIC_SPARK,
                    origin.clone().add(direction.clone().multiply(i)),
                    1,
                    0,
                    0.1,
                    0,
                    0);
        }
        List<Entity> nearby =
                world.getNearbyEntities(origin, range, 10, range).stream().toList();
        int kills = 0;
        for (Entity entity : nearby) {
            if (!isHostileTarget(player, entity)) {
                continue;
            }
            LivingEntity living = (LivingEntity) entity;
            Vector to = living.getLocation().toVector().subtract(origin.toVector());
            if (to.lengthSquared() > (double) range * range) {
                continue;
            }
            Vector flat = to.clone().setY(0);
            if (!allDirections && flat.lengthSquared() >= 0.01 && flat.normalize().dot(direction) < 0.85) {
                continue;
            }
            living.setNoDamageTicks(0);
            damageSkill(player, living, base, waveMultiplier, item, stats);
            if (living.isDead()) {
                kills++;
            }
        }
        return kills;
    }

    private void damageSkill(
            Player player, LivingEntity victim, double base, double multiplier, SkillItem item, CombatStats stats) {
        dealItemCombatDamage(player, victim, base, multiplier * item.powerMultiplier(), item, stats);
    }

    boolean dealSkillDamage(
            Player player, LivingEntity target, double base, double multiplier, SkillItem item, CombatStats stats) {
        return dealSkillDamage(player, target, base, multiplier, item, stats, null, 0.0);
    }

    boolean dealSkillDamage(
            Player player,
            LivingEntity target,
            double base,
            double multiplier,
            SkillItem item,
            CombatStats stats,
            ElementType overrideElement) {
        return dealSkillDamage(player, target, base, multiplier, item, stats, overrideElement, 0.0);
    }

    boolean dealSkillDamage(
            Player player,
            LivingEntity target,
            double base,
            double multiplier,
            SkillItem item,
            CombatStats stats,
            ElementType overrideElement,
            double bonusCritChancePercent) {
        double effectiveMult = multiplier * (item == null ? 1.0 : item.powerMultiplier());
        return dealCombatDamage(player, target, base, effectiveMult, item, overrideElement, stats, bonusCritChancePercent, true);
    }

    boolean dealDirectCombatDamage(
            Player player,
            LivingEntity target,
            double base,
            double multiplier,
            ElementType element,
            CombatStats stats) {
        return dealCombatDamage(player, target, base, multiplier, null, element, stats, 0.0, true);
    }

    boolean dealDirectCombatDamage(
            Player player,
            LivingEntity target,
            double base,
            double multiplier,
            ElementType element,
            CombatStats stats,
            boolean grantSouls) {
        return dealCombatDamage(player, target, base, multiplier, null, element, stats, 0.0, grantSouls);
    }

    private boolean dealItemCombatDamage(
            Player player,
            LivingEntity victim,
            double base,
            double effectiveMultiplier,
            SkillItem item,
            CombatStats stats) {
        return dealCombatDamage(player, victim, base, effectiveMultiplier, item, null, stats, 0.0, true);
    }

    private boolean dealCombatDamage(
            Player player,
            LivingEntity victim,
            double base,
            double effectiveMultiplier,
            SkillItem item,
            ElementType explicitElement,
            CombatStats stats,
            double bonusCritChancePercent,
            boolean grantSouls) {
        if (victim == null || victim.isDead() || PetTargetGuard.isProtectedPet(victim)) {
            return false;
        }
        SkillDefinition definition = item == null ? null : CombatSkills.byId(item.skillId()).orElse(null);
        ElementType element =
                explicitElement != null
                        ? explicitElement
                        : (item == null ? null : ElementType.forSkill(item.skillId(), item.evolved()));
        RuneModifiers mods = activeModifiers(player);
        double mark = markBonus(victim);
        double markPassive = (mark > 0.0 && passives.has(player, PassiveService.MARK)) ? 12.0 : 0.0;
        double soulDmg = (definition != null && definition.soulCost() > 0) ? stats.soulDamagePercent() : 0.0;
        double elemPassive = (element != null && passives.has(player, PassiveService.BERSERK)) ? 18.0 : 0.0;
        double elemDmg =
                (element != null || (definition != null && !definition.element().isBlank()))
                        ? (stats.elementDamagePercent()
                                + elemPassive
                                + (mods == null ? 0.0 : mods.elementDamagePct()))
                        : 0.0;
        double justDodge = modeService == null ? 0.0 : modeService.consumeJustDodgeBonus(player);
        double deadeyeBuff = (item != null && hasDeadeyeBuff(player)) ? 18.0 : 0.0;
        double apexSouls = (passives.has(player, PassiveService.KS_APEX) && souls.souls(player) >= 60) ? 15.0 : 0.0;
        double apexUlt = (passives.has(player, PassiveService.KS_APEX) && hasApexUltBuff(player)) ? 20.0 : 0.0;
        double vuln = vulnerabilityBonus(victim);
        double nextHit = consumeNextHitBuff(player);
        double allyBlessing = priestExecutor.allyDamageBonusPercent(player);
        double warcry = warriorExecutor.warcryDamageBonusPercent(player);

        boolean hasDebuff =
                mark > 0.0
                        || vuln > 0.0
                        || (elementalReactions != null
                                && elementalReactions.catalyzeVulnerabilityPercent(victim) > 0.0);
        if (item != null && definition != null && treeService != null) {
            CombatPlayer cp = store.getOrCreate(player);
            Set<String> activeJobRunes =
                    cp.job() == null ? Set.of() : cp.equippedJobRunes(cp.job());
            double targetDist =
                    player.getWorld().equals(victim.getWorld())
                            ? player.getLocation().distance(victim.getLocation())
                            : 0.0;
            AttributeInstance casterMaxAttr = player.getAttribute(Attribute.MAX_HEALTH);
            double casterMaxHp = casterMaxAttr == null ? 20.0 : Math.max(1.0, casterMaxAttr.getValue());
            double casterHpRatio = Math.max(0.0, Math.min(1.0, player.getHealth() / casterMaxHp));
            effectiveMultiplier *=
                    RuneEffectAggregator.skillMultiplier(
                            activeJobRunes, definition.id(), targetDist, hasDebuff, casterHpRatio);
        }

        double runeSkillOrUltPct =
                (item != null && mods != null)
                        ? (mods.skillDamagePct()
                                + (definition != null && definition.ultimate() ? mods.ultDamagePct() : 0.0))
                        : 0.0;
        double runeBossPct =
                (mods != null && (isElite(victim) || victim instanceof org.bukkit.entity.Boss))
                        ? mods.bossDamagePct()
                        : 0.0;
        double runeUndeadNightPct =
                (mods != null && (isUndeadTarget(victim) || isNightWorld(victim.getWorld())))
                        ? mods.undeadNightPct()
                        : 0.0;
        double fullSoulPct = 0.0;
        if (mods != null && mods.fullSoulDamagePct() > 0) {
            int cap = souls.cap(player);
            if (cap > 0 && souls.souls(player) >= 0.7 * cap) {
                fullSoulPct = mods.fullSoulDamagePct();
            }
        }

        double damagePct =
                stats.damagePercent()
                        + stats.skillDamagePercent()
                        + (mods == null ? 0.0 : mods.damagePct())
                        + runeSkillOrUltPct
                        + runeBossPct
                        + runeUndeadNightPct
                        + fullSoulPct
                        + soulDmg
                        + elemDmg
                        + (isElite(victim) ? stats.eliteDamagePercent() : 0)
                        + mark
                        + markPassive
                        + vuln
                        + consumeBackstep(player)
                        + justDodge
                        + nextHit
                        + deadeyeBuff
                        + apexSouls
                        + apexUlt
                        + allyBlessing
                        + warcry;
        double critChance =
                config.critBasePercent()
                        + stats.critChancePercent()
                        + Math.max(0.0, bonusCritChancePercent)
                        + (passives.has(player, PassiveService.CRIT) ? 6.0 : 0.0)
                        + (mark > 0.0 && passives.has(player, PassiveService.PREDATOR) ? 10.0 : 0.0)
                        + (mods == null ? 0.0 : mods.critChancePct())
                        + (mods != null && definition != null && definition.soulCost() > 0
                                ? mods.soulSkillCritPct()
                                : 0.0);
        boolean crit = DamageMath.rollCrit(critChance, ThreadLocalRandom.current());
        double critDamage =
                Math.max(
                        0.0,
                        config.critDamageBasePercent()
                                + stats.critDamagePercent()
                                + (passives.has(player, PassiveService.SNIPER) ? 25.0 : 0.0)
                                + (mods == null ? 0.0 : mods.critDamagePct()));
        double damage =
                DamageMath.skillDamage(
                        base, effectiveMultiplier, Math.max(0.0, damagePct), crit, critDamage);
        if (damagePct < 0.0) {
            damage *= Math.max(0.20, 1.0 + damagePct / 100.0);
        }
        damage = applyElementalModifiers(player, victim, element, damage);
        damage = DamageMath.clamp(damage, config.skillDamageCap());
        victim.getWorld().spawnParticle(Particle.CRIT, victim.getLocation().add(0, 1, 0), 8, 0.2, 0.2, 0.2, 0.1);
        if (crit) {
            player.playSound(victim.getLocation(), Sound.ENTITY_PLAYER_ATTACK_CRIT, 0.8f, 1.3f);
        }
        double finalDamage = damage;
        boolean isDummy = dummyService != null && dummyService.isDummy(victim);
        double before = Math.max(0.0, victim.getHealth()) + Math.max(0.0, victim.getAbsorptionAmount());
        runSkillDamage(element, () -> victim.damage(finalDamage, player));
        double after = Math.max(0.0, victim.getHealth()) + Math.max(0.0, victim.getAbsorptionAmount());
        boolean hitLanded = !isDummy && (victim.isDead() || after < before - 1.0e-6);
        if (hitLanded && mods != null) {
            double lsPct =
                    (mods.bloodMagic() && (definition == null || definition.soulCost() <= 0))
                            ? Math.max(0.0, mods.lifestealPct() - 5.0)
                            : mods.lifestealPct();
            if (lsPct > 0.0 && !player.isDead() && player.getHealth() > 0.0) {
                double dealt = Math.max(0.0, before - after);
                double heal = Math.max(0.0, dealt * (lsPct / 100.0));
                if (heal > 0.01) {
                    AttributeInstance maxAttr = player.getAttribute(Attribute.MAX_HEALTH);
                    double maxHp = maxAttr == null ? 20.0 : Math.max(1.0, maxAttr.getValue());
                    player.setHealth(Math.min(maxHp, player.getHealth() + heal));
                }
            }
        }
        if (grantSouls && hitLanded) {
            int barrageSoul =
                    (definition != null
                                    && (HunterSkills.RAPID.equals(definition.id())
                                            || HunterSkills.RAIN.equals(definition.id()))
                                    && passives.has(player, PassiveService.BARRAGE))
                            ? 2
                            : 0;
            int blessingSoul = priestExecutor.allySoulBonus(player);
            souls.add(player, config.soulPerSkillHit() + barrageSoul + blessingSoul);
        }
        if ((hitLanded || isDummy) && crit && item != null && passives.has(player, PassiveService.KS_DEADEYE)) {
            triggerDeadeye(player);
        }
        if (hitLanded || isDummy) {
            emitSkillHitFeedback(player, victim, finalDamage, crit, false, element, true);
            triggerElementalReaction(player, victim, element, finalDamage, elemDmg, isDummy);
        }
        return hitLanded;
    }

    private double applyElementalModifiers(
            Player player, LivingEntity victim, ElementType element, double damage) {
        if (elementalReactions == null) {
            return damage;
        }
        double biomeBonus = element == null ? 0.0 : Math.max(0.0, elementalReactions.biomeBonusPercent(player, element));
        double catalyzeBonus = Math.max(0.0, elementalReactions.catalyzeVulnerabilityPercent(victim));
        double out = damage;
        if (biomeBonus > 0.0) {
            out *= 1.0 + biomeBonus / 100.0;
        }
        if (catalyzeBonus > 0.0) {
            out *= 1.0 + catalyzeBonus / 100.0;
        }
        return out;
    }

    private void triggerElementalReaction(
            Player player,
            LivingEntity victim,
            ElementType element,
            double baseDamage,
            double elemDmgPct,
            boolean isDummy) {
        if (elementalReactions == null
                || element == null
                || victim == null
                || victim.isDead()
                || PetTargetGuard.isProtectedPet(victim)) {
            return;
        }
        RuneModifiers mods = activeModifiers(player);
        double reactionBonusPct =
                (passives.has(player, PassiveService.BERSERK) ? 25.0 : 0.0)
                        + (mods == null ? 0.0 : mods.reactionDamagePct());
        double reactionRadiusBonus = mods == null ? 0.0 : mods.reactionRadiusBonus();
        long icdReductionMs = mods == null ? 0L : Math.max(0L, mods.reactionIcdReductionMs());
        ElementalReactionService.ReactionOutcome outcome =
                elementalReactions.recordHit(
                        player,
                        victim,
                        element,
                        baseDamage,
                        elemDmgPct,
                        reactionBonusPct,
                        reactionRadiusBonus,
                        icdReductionMs,
                        (splashTarget, splashDamage) -> {
                            double clamped = DamageMath.clamp(splashDamage, config.skillDamageCap());
                            if (clamped <= 0.0 || splashTarget.isDead()) {
                                return false;
                            }
                            boolean splashDummy =
                                    dummyService != null && dummyService.isDummy(splashTarget);
                            double before =
                                    Math.max(0.0, splashTarget.getHealth())
                                            + Math.max(0.0, splashTarget.getAbsorptionAmount());
                            splashTarget.setNoDamageTicks(0);
                            runSkillDamage(element, () -> splashTarget.damage(clamped, player));
                            double after =
                                    Math.max(0.0, splashTarget.getHealth())
                                            + Math.max(0.0, splashTarget.getAbsorptionAmount());
                            boolean splashHit =
                                    !splashDummy
                                            && (splashTarget.isDead() || after < before - 1.0e-6);
                            if ((splashHit || splashDummy) && motionBroadcaster != null) {
                                CombatJob casterJob = store.getOrCreate(player).job();
                                motionBroadcaster.broadcastHitFeedback(
                                        player,
                                        entityHitLocation(splashTarget),
                                        clamped,
                                        false,
                                        false,
                                        true,
                                        false,
                                        casterJob,
                                        element);
                            }
                            return splashHit;
                        });
        if (outcome == null) {
            return;
        }
        double reactionDamage = DamageMath.clamp(outcome.bonusDamage(), config.skillDamageCap());
        if (reactionDamage > 0.0 && !victim.isDead()) {
            victim.setNoDamageTicks(0);
            runSkillDamage(element, () -> victim.damage(reactionDamage, player));
            if (motionBroadcaster != null) {
                CombatJob casterJob = store.getOrCreate(player).job();
                motionBroadcaster.broadcastHitFeedback(
                        player,
                        entityHitLocation(victim),
                        reactionDamage,
                        false,
                        false,
                        true,
                        false,
                        casterJob,
                        element);
            }
        }
        if (!isDummy) {
            boolean isMage = store.getOrCreate(player).job() == CombatJob.MAGE;
            int totalReactionSouls =
                    outcome.soulRefund()
                            + (isMage ? 6 : 0)
                            + (mods == null ? 0 : Math.max(0, mods.reactionSoulRefundBonus()));
            if (totalReactionSouls > 0) {
                souls.add(player, totalReactionSouls);
            }
        }
        if (isDummy || (dummyService != null && dummyService.isDummy(victim))) {
            dummyService.recordReaction(victim);
        }
    }

    public boolean isSkillDamage() {
        return skillDamageDepth.get() > 0;
    }

    /**
     * 元素付きスキルダメージ実行（B-275 §3.3-1）。既存の {@link #isSkillDamage()} 計測に加え、
     * 同一スレッドのボス体勢リスナーへ {@link BossHitContext} で元素を伝播する。
     * ネスト時は {@link BossHitContext#run} が外側の値を復元する。ダメージ計算・順序は変えない。
     */
    private void runSkillDamage(ElementType element, Runnable action) {
        BossHitContext.run(CombatBossElement.from(element), () -> runSkillDamage(action));
    }

    private void runSkillDamage(Runnable action) {
        int depth = skillDamageDepth.get();
        skillDamageDepth.set(depth + 1);
        try {
            action.run();
        } finally {
            if (depth <= 0) {
                skillDamageDepth.remove();
            } else {
                skillDamageDepth.set(depth);
            }
        }
    }

    boolean hasCurse(LivingEntity target) {
        return necromancerExecutor.hasCurse(target);
    }

    private void emitSkillHitFeedback(
            Player player,
            LivingEntity victim,
            double damage,
            boolean crit,
            boolean reaction,
            ElementType element,
            boolean recordTarget) {
        if (player == null || victim == null) {
            return;
        }
        if (recordTarget && targetTracker != null) {
            targetTracker.recordHit(player, victim);
        }
        CombatJob job = store.getOrCreate(player).job();
        Location hitLoc = entityHitLocation(victim);
        if (hitLoc == null) {
            return;
        }
        if (motionBroadcaster != null) {
            motionBroadcaster.broadcastHitFeedback(
                    player, hitLoc, damage, crit, false, reaction, false, job, element);
        }
        if (job != null && recordTarget) {
            CombatSkillVfxEffects.playJobHitSound(player, hitLoc, job, crit, false);
        }
    }

    private static Location entityHitLocation(LivingEntity victim) {
        if (victim == null) {
            return null;
        }
        Location loc = victim.getLocation();
        if (loc == null) {
            return null;
        }
        return loc.clone().add(0.0, Math.max(0.8, victim.getHeight() * 0.55), 0.0);
    }

    public double markBonus(LivingEntity victim) {
        if (victim == null) {
            return 0.0;
        }
        HunterTiers.MarkState mark = marks.get(victim.getUniqueId());
        if (mark == null) {
            return 0.0;
        }
        if (mark.expiryMillis() <= System.currentTimeMillis()) {
            marks.remove(victim.getUniqueId());
            return 0.0;
        }
        return HunterTiers.effectiveMarkBonusPercent(mark.tier(), mark.evolved());
    }

    public double consumeBackstep(Player player) {
        UUID id = player.getUniqueId();
        BackstepState state = backstepState.get(id);
        if (state == null) {
            return 0.0;
        }
        if (state.expiry() < System.currentTimeMillis() || state.charges() <= 0) {
            backstepState.remove(id);
            return 0.0;
        }
        if (state.charges() <= 1) {
            backstepState.remove(id);
        } else {
            backstepState.put(
                    id,
                    new BackstepState(
                            state.expiry(), state.charges() - 1, state.bonusPercent()));
        }
        return state.bonusPercent();
    }

    private void applyMark(LivingEntity target, long durationMillis, int tier, boolean evolved) {
        if (target == null || PetTargetGuard.isProtectedPet(target)) {
            return;
        }
        long now = System.currentTimeMillis();
        HunterTiers.MarkState existing = marks.get(target.getUniqueId());
        HunterTiers.MarkState merged = HunterTiers.mergeMark(existing, now, durationMillis, tier, evolved);
        if (merged == existing && existing != null) {
            return;
        }
        marks.put(target.getUniqueId(), merged);
        int glowTicks = (int) Math.max(1L, (merged.expiryMillis() - now) / 50L);
        target.addPotionEffect(
                new PotionEffect(PotionEffectType.GLOWING, glowTicks, 0, false, false, true));
    }

    private static boolean isElite(LivingEntity entity) {
        return entity.getScoreboardTags().contains("fugu_elite")
                || entity.getScoreboardTags().contains("fugu_elite_leader")
                || entity.getScoreboardTags().contains("fugu_combat_crazy_elite")
                || entity.getScoreboardTags().contains("fugu_hunt_boss");
    }

    private static boolean isUndeadTarget(LivingEntity victim) {
        if (victim == null) {
            return false;
        }
        return switch (victim.getType()) {
            case ZOMBIE,
                    ZOMBIE_VILLAGER,
                    HUSK,
                    DROWNED,
                    SKELETON,
                    STRAY,
                    WITHER_SKELETON,
                    PHANTOM,
                    WITHER,
                    ZOGLIN,
                    SKELETON_HORSE,
                    ZOMBIE_HORSE,
                    BOGGED -> true;
            default -> false;
        };
    }

    private static boolean isNightWorld(World world) {
        if (world == null) {
            return false;
        }
        long t = world.getTime() % 24_000L;
        return t >= 13_000L && t < 23_000L;
    }

    LivingEntity raycastEntity(Player player, double range) {
        RayTraceResult result =
                player.getWorld()
                        .rayTraceEntities(
                                player.getEyeLocation(),
                                player.getEyeLocation().getDirection().normalize(),
                                range,
                                0.6,
                                entity -> isHostileTarget(player, entity));
        return result == null || !(result.getHitEntity() instanceof LivingEntity living) ? null : living;
    }

    public static double crossbowBase() {
        return 9.0;
    }

    private void tick() {
        long now = System.currentTimeMillis();
        for (Trap trap : traps) {
            if (now >= trap.expiry()) {
                traps.remove(trap);
                continue;
            }
            for (Entity entity : trap.location().getWorld().getNearbyEntities(trap.location(), 1.5, 1.5, 1.5)) {
                if (!isHostileTarget(null, entity)) {
                    continue;
                }
                triggerTrap(trap, (LivingEntity) entity);
                traps.remove(trap);
                break;
            }
        }
        for (Rain rain : rains) {
            if (now >= rain.expiry()) {
                rains.remove(rain);
                rainStrikeAt.remove(rain);
                continue;
            }
            // BUG-035: per-instance 1000ms gate so 250ms ticker never double-hits.
            if (now - rain.lastTickAtMs() < 1_000L) {
                continue;
            }
            rain.lastTickAtMs(now);
            Player owner = plugin.getServer().getPlayer(rain.owner());
            if (owner == null
                    || !owner.isOnline()
                    || rain.center().getWorld() == null
                    || !owner.getWorld().equals(rain.center().getWorld())) {
                continue;
            }
            CombatStats stats = statsService.stats(owner);
            boolean evolved = rain.item().evolved();
            int tier = rain.item().uniqueTier();
            LivingEntity strike = null;
            int seen = 0;
            for (Entity entity : rain.center().getWorld().getNearbyEntities(
                    rain.center(), rain.radius(), rain.radius(), rain.radius())) {
                if (!isHostileTarget(owner, entity)) {
                    continue;
                }
                LivingEntity living = (LivingEntity) entity;
                damageSkill(owner, living, 5.0, 1.0, rain.item(), stats);
                if (evolved || HunterTiers.rainSlows(tier)) {
                    living.addPotionEffect(
                            new PotionEffect(
                                    PotionEffectType.SLOWNESS, 40, 1, false, true, true));
                }
                if (evolved && tier >= 3) {
                    seen++;
                    if (ThreadLocalRandom.current().nextInt(seen) == 0) {
                        strike = living;
                    }
                }
            }
            if (evolved && tier >= 3 && strike != null) {
                Long last = rainStrikeAt.get(rain);
                if (last == null || now - last >= 2_000L) {
                    strike.setNoDamageTicks(0);
                    damageSkill(owner, strike, 5.0, 2.0, rain.item(), stats);
                    rainStrikeAt.put(rain, now);
                    strike.getWorld()
                            .spawnParticle(
                                    Particle.ELECTRIC_SPARK,
                                    strike.getLocation().add(0, 1, 0),
                                    18,
                                    0.4,
                                    0.6,
                                    0.4,
                                    0.05);
                    strike.getWorld()
                            .playSound(
                                    strike.getLocation(),
                                    Sound.ENTITY_LIGHTNING_BOLT_THUNDER,
                                    0.5f,
                                    1.6f);
                }
            }
            rain.center()
                    .getWorld()
                    .spawnParticle(
                            Particle.CRIT,
                            rain.center(),
                            10,
                            rain.radius(),
                            0.3,
                            rain.radius(),
                            0.05);
        }
        marks.entrySet().removeIf(entry -> entry.getValue().expiryMillis() <= now);
        vulnerabilities.entrySet().removeIf(entry -> entry.getValue().expiryMs() <= now);
        nextHitBuffs.entrySet().removeIf(entry -> entry.getValue().expiryMs() <= now);
        warriorExecutor.tick();
        mageExecutor.tick();
        assassinExecutor.tick();
        priestExecutor.tick();
        necromancerExecutor.tick();
    }

    private void triggerTrap(Trap trap, LivingEntity victim) {
        Player owner = plugin.getServer().getPlayer(trap.owner());
        if (owner == null || !owner.isOnline()) {
            return;
        }
        CombatStats stats = statsService.stats(owner);
        RuneModifiers mods = activeModifiers(owner);
        boolean trapper = passives.has(owner, PassiveService.TRAPPER);
        ElementType element = ElementType.forSkill(trap.item().skillId(), trap.item().evolved());
        double mark = markBonus(victim);
        double markPassive = (mark > 0.0 && passives.has(owner, PassiveService.MARK)) ? 12.0 : 0.0;
        double vuln = vulnerabilityBonus(victim);
        boolean hasDebuff =
                mark > 0.0
                        || vuln > 0.0
                        || (elementalReactions != null
                                && elementalReactions.catalyzeVulnerabilityPercent(victim) > 0.0);
        double elemPassive = passives.has(owner, PassiveService.BERSERK) ? 18.0 : 0.0;
        double elemDmg =
                stats.elementDamagePercent()
                        + elemPassive
                        + (mods == null ? 0.0 : mods.elementDamagePct());
        double apexSouls = (passives.has(owner, PassiveService.KS_APEX) && souls.souls(owner) >= 60) ? 15.0 : 0.0;
        double apexUlt = (passives.has(owner, PassiveService.KS_APEX) && hasApexUltBuff(owner)) ? 20.0 : 0.0;
        double runeBossPct =
                (mods != null && (isElite(victim) || victim instanceof org.bukkit.entity.Boss))
                        ? mods.bossDamagePct()
                        : 0.0;
        double runeUndeadNightPct =
                (mods != null && (isUndeadTarget(victim) || isNightWorld(victim.getWorld())))
                        ? mods.undeadNightPct()
                        : 0.0;
        double fullSoulPct = 0.0;
        if (mods != null && mods.fullSoulDamagePct() > 0) {
            int cap = souls.cap(owner);
            if (cap > 0 && souls.souls(owner) >= 0.7 * cap) {
                fullSoulPct = mods.fullSoulDamagePct();
            }
        }
        double skillMult = 1.0;
        if (treeService != null) {
            CombatPlayer cp = store.getOrCreate(owner);
            Set<String> activeJobRunes =
                    cp.job() == null ? Set.of() : cp.equippedJobRunes(cp.job());
            double targetDist =
                    owner.getWorld().equals(victim.getWorld())
                            ? owner.getLocation().distance(victim.getLocation())
                            : 0.0;
            AttributeInstance ownerMaxAttr = owner.getAttribute(Attribute.MAX_HEALTH);
            double ownerMaxHp = ownerMaxAttr == null ? 20.0 : Math.max(1.0, ownerMaxAttr.getValue());
            double casterHpRatio = Math.max(0.0, Math.min(1.0, owner.getHealth() / ownerMaxHp));
            skillMult =
                    RuneEffectAggregator.skillMultiplier(
                            activeJobRunes, HunterSkills.TRAP, targetDist, hasDebuff, casterHpRatio);
        }
        double damagePct =
                stats.damagePercent()
                        + stats.skillDamagePercent()
                        + (mods == null ? 0.0 : mods.damagePct() + mods.skillDamagePct())
                        + runeBossPct
                        + runeUndeadNightPct
                        + fullSoulPct
                        + stats.soulDamagePercent()
                        + elemDmg
                        + (isElite(victim) ? stats.eliteDamagePercent() : 0)
                        + mark
                        + markPassive
                        + apexSouls
                        + apexUlt;
        double critChance =
                config.critBasePercent()
                        + stats.critChancePercent()
                        + (passives.has(owner, PassiveService.CRIT) ? 6.0 : 0.0)
                        + (mark > 0.0 && passives.has(owner, PassiveService.PREDATOR) ? 10.0 : 0.0)
                        + (mods == null ? 0.0 : mods.critChancePct() + mods.soulSkillCritPct());
        boolean crit = DamageMath.rollCrit(critChance, ThreadLocalRandom.current());
        double critDamage =
                Math.max(
                        0.0,
                        config.critDamageBasePercent()
                                + stats.critDamagePercent()
                                + (passives.has(owner, PassiveService.SNIPER) ? 25.0 : 0.0)
                                + (mods == null ? 0.0 : mods.critDamagePct()));
        double baseTrap = 20.0 * (trapper ? 1.2 : 1.0);
        double effectivePower = trap.item().powerMultiplier() * skillMult;
        double damage =
                DamageMath.skillDamage(
                        baseTrap, effectivePower, Math.max(0.0, damagePct), crit, critDamage);
        if (damagePct < 0.0) {
            damage *= Math.max(0.20, 1.0 + damagePct / 100.0);
        }
        damage = applyElementalModifiers(owner, victim, element, damage);
        damage = DamageMath.clamp(damage, config.skillDamageCap());
        double finalDamage = damage;
        boolean isDummy = dummyService != null && dummyService.isDummy(victim);
        if (crit) {
            victim.getWorld().spawnParticle(Particle.CRIT, victim.getLocation().add(0, 1, 0), 8, 0.2, 0.2, 0.2, 0.1);
            owner.playSound(victim.getLocation(), Sound.ENTITY_PLAYER_ATTACK_CRIT, 0.8f, 1.3f);
        }
        double before = Math.max(0.0, victim.getHealth()) + Math.max(0.0, victim.getAbsorptionAmount());
        runSkillDamage(element, () -> victim.damage(finalDamage, owner));
        double after = Math.max(0.0, victim.getHealth()) + Math.max(0.0, victim.getAbsorptionAmount());
        boolean hitLanded = !isDummy && (victim.isDead() || after < before - 1.0e-6);
        if (hitLanded && mods != null && mods.lifestealPct() > 0.0 && !owner.isDead() && owner.getHealth() > 0.0) {
            double dealt = Math.max(0.0, before - after);
            double heal = Math.max(0.0, dealt * (mods.lifestealPct() / 100.0));
            if (heal > 0.01) {
                AttributeInstance maxAttr = owner.getAttribute(Attribute.MAX_HEALTH);
                double maxHp = maxAttr == null ? 20.0 : Math.max(1.0, maxAttr.getValue());
                owner.setHealth(Math.min(maxHp, owner.getHealth() + heal));
            }
        }
        int duration =
                trap.item().evolved()
                        ? 50 + (trap.item().uniqueTier() >= 2 ? 20 : 0)
                        : (trap.item().uniqueTier() >= 2 ? 60 : 40);
        if (trapper) {
            duration = Math.max(1, (int) Math.round(duration * 1.2));
        }
        victim.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, duration, 100, false, true, true));
        int bleedTicks = trap.item().evolved() ? 4 : 3;
        if (trapper) {
            bleedTicks = Math.max(1, (int) Math.round(bleedTicks * 1.2));
        }
        applyBleed(trap.owner(), victim, bleedTicks);
        victim.getWorld().spawnParticle(Particle.EXPLOSION, victim.getLocation(), 3, 0.3, 0.3, 0.3, 0);
        owner.playSound(victim.getLocation(), Sound.BLOCK_TRIPWIRE_ATTACH, 1.0f, 0.7f);
        if (trap.item().uniqueTier() >= 3) {
            double radius = Math.max(1.0, 3.0 + effectiveAoeBonus(owner, stats));
            double aoeDmg = 15.0 * (trapper ? 1.2 : 1.0);
            for (Entity entity : victim.getWorld().getNearbyEntities(victim.getLocation(), radius, radius, radius)) {
                if (isHostileTarget(owner, entity)) {
                    LivingEntity living = (LivingEntity) entity;
                    boolean aoeDummy = dummyService != null && dummyService.isDummy(living);
                    double aoeBefore =
                            Math.max(0.0, living.getHealth())
                                    + Math.max(0.0, living.getAbsorptionAmount());
                    living.setNoDamageTicks(0);
                    runSkillDamage(element, () -> living.damage(aoeDmg, owner));
                    double aoeAfter =
                            Math.max(0.0, living.getHealth())
                                    + Math.max(0.0, living.getAbsorptionAmount());
                    if (aoeDummy || living.isDead() || aoeAfter < aoeBefore - 1.0e-6) {
                        emitSkillHitFeedback(owner, living, aoeDmg, false, false, element, false);
                    }
                }
            }
            victim.getWorld().spawnParticle(Particle.EXPLOSION_EMITTER, victim.getLocation(), 1);
        }
        if (hitLanded) {
            souls.add(owner, config.soulPerSkillHit());
        }
        if (hitLanded || isDummy) {
            emitSkillHitFeedback(owner, victim, finalDamage, crit, false, element, true);
            triggerElementalReaction(owner, victim, element, finalDamage, elemDmg, isDummy);
        }
    }

    /** Trap bleed: three 1-damage ticks over three seconds. No soul gain. */
    private void applyBleed(UUID ownerId, LivingEntity victim, int ticks) {
        for (int tick = 1; tick <= Math.max(0, ticks); tick++) {
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (victim == null
                                        || victim.isDead()
                                        || !victim.isValid()
                                        || PetTargetGuard.isProtectedPet(victim)) {
                                    return;
                                }
                                Player owner = plugin.getServer().getPlayer(ownerId);
                                if (owner == null
                                        || !owner.isOnline()
                                        || !owner.getWorld().equals(victim.getWorld())) {
                                    return;
                                }
                                runSkillDamage(ElementType.NATURE, () -> victim.damage(1.0, owner));
                                emitSkillHitFeedback(
                                        owner, victim, 1.0, false, false, ElementType.NATURE, false);
                                victim.getWorld()
                                        .spawnParticle(
                                                Particle.CRIT,
                                                victim.getLocation().add(0, 1, 0),
                                                2,
                                                0.15,
                                                0.15,
                                                0.15,
                                                0.01);
                            },
                            tick * 20L);
        }
    }



    int effectiveCastSpeed(Player player, CombatStats stats) {
        int bonus = passives.has(player, PassiveService.QUICK) ? 8 : 0;
        RuneModifiers mods = activeModifiers(player);
        int runeBonus = mods == null ? 0 : mods.castSpeedPct();
        return Math.min(50, Math.max(0, stats.castSpeedPercent() + bonus + runeBonus));
    }

    double effectiveSkillRange(Player player, CombatStats stats) {
        double bonus = passives.has(player, PassiveService.SNIPER) ? 3.0 : 0.0;
        RuneModifiers mods = activeModifiers(player);
        double runeBonus = mods == null ? 0.0 : mods.skillRangeBonus();
        return Math.max(0.0, stats.effectiveSkillRangeBonus() + bonus + runeBonus);
    }

    double effectiveAoeBonus(Player player, CombatStats stats) {
        double base = stats == null ? 0.0 : stats.effectiveAoeBonus();
        RuneModifiers mods = activeModifiers(player);
        double runeBonus = mods == null ? 0.0 : mods.aoeBonus();
        return Math.max(-1.5, base + runeBonus);
    }

    double scaledHealAmount(Player caster, double baseAmount, CombatStats stats) {
        if (!Double.isFinite(baseAmount) || baseAmount <= 0.0) {
            return 0.0;
        }
        CombatStats effectiveStats =
                stats != null
                        ? stats
                        : (caster == null ? CombatStats.empty() : statsService.stats(caster));
        RuneModifiers mods = activeModifiers(caster);
        int healing = effectiveStats.healingPercent() + (mods == null ? 0 : mods.healingPct());
        double scale = Math.max(0.20, 1.0 + Math.min(300, healing) / 100.0);
        return baseAmount * scale;
    }

    double healEntity(Player caster, Player target, double baseAmount, CombatStats stats) {
        if (target == null
                || !target.isOnline()
                || target.isDead()
                || target.getHealth() <= 0.0
                || !Double.isFinite(baseAmount)
                || baseAmount <= 0.0) {
            return 0.0;
        }
        double scaled = scaledHealAmount(caster, baseAmount, stats);
        AttributeInstance maxAttr = target.getAttribute(Attribute.MAX_HEALTH);
        double maxHp = maxAttr == null ? 20.0 : Math.max(1.0, maxAttr.getValue());
        double before = target.getHealth();
        double next = Math.min(maxHp, before + scaled);
        target.setHealth(next);
        Location fx = target.getLocation().add(0, 1.1, 0);
        target.getWorld().spawnParticle(Particle.HEART, fx, 3, 0.3, 0.3, 0.3, 0.02);
        target.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, fx, 6, 0.35, 0.35, 0.35, 0.02);
        double healed = Math.max(0.0, next - before);
        if (healed > 0.01 && caster != null && motionBroadcaster != null) {
            CombatJob casterJob = store.getOrCreate(caster).job();
            ElementType healElem = casterJob == CombatJob.PRIEST ? ElementType.LIGHT : null;
            motionBroadcaster.broadcastHitFeedback(
                    caster, fx, healed, false, false, false, true, casterJob, healElem);
        }
        return healed;
    }

    void grantAbsorptionShield(Player target, double amount, int durationTicks) {
        grantAbsorptionShield(target, target, amount, durationTicks);
    }

    void grantAbsorptionShield(Player caster, Player target, double amount, int durationTicks) {
        if (target == null
                || !target.isOnline()
                || target.isDead()
                || !Double.isFinite(amount)
                || amount <= 0.0) {
            return;
        }
        RuneModifiers mods = activeModifiers(caster != null ? caster : target);
        double shieldScale =
                mods == null ? 1.0 : Math.max(0.25, 1.0 + mods.shieldStrengthPct() / 100.0);
        double effectiveAmount = amount * shieldScale;
        int amplifier = Math.max(0, Math.min(7, (int) Math.ceil(effectiveAmount / 4.0) - 1));
        target.addPotionEffect(
                new PotionEffect(
                        PotionEffectType.ABSORPTION,
                        Math.max(20, durationTicks),
                        amplifier,
                        false,
                        true,
                        true));
        double capped = Math.min(effectiveAmount, (amplifier + 1) * 4.0);
        target.setAbsorptionAmount(Math.max(target.getAbsorptionAmount(), capped));
    }

    boolean isSafeStandLocation(Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return false;
        }
        World world = loc.getWorld();
        double y = loc.getY();
        if (!Double.isFinite(y)
                || y < world.getMinHeight() + 1
                || y + 1.85 > world.getMaxHeight()) {
            return false;
        }
        int bx = Location.locToBlock(loc.getX());
        int bz = Location.locToBlock(loc.getZ());
        double[] sampleOffsets = {0.05, 0.95, 1.82};
        for (double offset : sampleOffsets) {
            Block block = world.getBlockAt(bx, Location.locToBlock(y + offset), bz);
            if (!block.isPassable() || TELEPORT_HAZARDS.contains(block.getType())) {
                return false;
            }
        }
        int startBelowY = Location.locToBlock(y - 0.05);
        int minBelowY = Math.max(world.getMinHeight(), startBelowY - 3);
        for (int by = startBelowY; by >= minBelowY; by--) {
            Block below = world.getBlockAt(bx, by, bz);
            if (TELEPORT_HAZARDS.contains(below.getType())) {
                return false;
            }
            if (!below.isPassable()) {
                return true;
            }
        }
        return false;
    }

    boolean isDummy(Entity entity) {
        return dummyService != null && dummyService.isDummy(entity);
    }

    boolean isHostileTarget(Player caster, Entity e) {
        if (!(e instanceof LivingEntity living) || e instanceof Player || living.isDead() || !living.isValid()) {
            return false;
        }
        if (living.getScoreboardTags().contains(NecroMinionManager.TAG_MINION)) {
            return false;
        }
        if (PetTargetGuard.isProtectedPet(living)) {
            return false;
        }
        if (living instanceof ArmorStand) {
            return dummyService != null && dummyService.isDummy(living);
        }
        return true;
    }

    List<LivingEntity> nearbyHostiles(Player caster, Location center, double radius) {
        if (center == null || center.getWorld() == null || radius <= 0.0) {
            return List.of();
        }
        double rSq = radius * radius;
        List<LivingEntity> out = new ArrayList<>();
        for (Entity entity : center.getWorld().getNearbyEntities(center, radius, radius, radius)) {
            if (isHostileTarget(caster, entity) && entity.getLocation().distanceSquared(center) <= rSq) {
                out.add((LivingEntity) entity);
            }
        }
        return out;
    }

    List<Player> nearbyAllies(Player caster, Location center, double radius) {
        if (center == null || center.getWorld() == null || radius <= 0.0) {
            return List.of();
        }
        double rSq = radius * radius;
        List<Player> out = new ArrayList<>();
        for (Player player : center.getWorld().getPlayers()) {
            if (player.isOnline()
                    && !player.isDead()
                    && player.getGameMode() != GameMode.SPECTATOR
                    && player.getLocation().distanceSquared(center) <= rSq) {
                out.add(player);
            }
        }
        return out;
    }

    void applyVulnerability(LivingEntity target, double bonusPercent, long durationMs) {
        if (target == null
                || bonusPercent <= 0.0
                || durationMs <= 0L
                || PetTargetGuard.isProtectedPet(target)) {
            return;
        }
        long now = System.currentTimeMillis();
        long expiry = now + durationMs;
        vulnerabilities.compute(
                target.getUniqueId(),
                (ignored, existing) -> {
                    if (existing == null || existing.expiryMs() <= now) {
                        return new VulnerabilityState(bonusPercent, expiry);
                    }
                    if (bonusPercent > existing.bonusPercent()) {
                        return new VulnerabilityState(bonusPercent, Math.max(expiry, existing.expiryMs()));
                    }
                    if (bonusPercent == existing.bonusPercent()) {
                        return new VulnerabilityState(existing.bonusPercent(), Math.max(expiry, existing.expiryMs()));
                    }
                    return existing;
                });
    }

    double vulnerabilityBonus(LivingEntity target) {
        if (target == null) {
            return 0.0;
        }
        VulnerabilityState state = vulnerabilities.get(target.getUniqueId());
        if (state == null) {
            return 0.0;
        }
        if (state.expiryMs() <= System.currentTimeMillis()) {
            vulnerabilities.remove(target.getUniqueId(), state);
            return 0.0;
        }
        return state.bonusPercent();
    }

    void grantNextHitBuff(Player player, double bonusPercent, long durationMs) {
        if (player == null || bonusPercent <= 0.0 || durationMs <= 0L) {
            return;
        }
        long expiry = System.currentTimeMillis() + durationMs;
        nextHitBuffs.compute(
                player.getUniqueId(),
                (ignored, existing) -> {
                    long now = System.currentTimeMillis();
                    if (existing == null || existing.expiryMs() <= now) {
                        return new NextHitBuffState(bonusPercent, expiry);
                    }
                    return new NextHitBuffState(
                            Math.max(existing.bonusPercent(), bonusPercent),
                            Math.max(existing.expiryMs(), expiry));
                });
    }

    double consumeNextHitBuff(Player player) {
        if (player == null) {
            return 0.0;
        }
        NextHitBuffState state = nextHitBuffs.remove(player.getUniqueId());
        if (state == null || state.expiryMs() <= System.currentTimeMillis()) {
            return 0.0;
        }
        return state.bonusPercent();
    }

    boolean isSkillInvulnerable(Player player, EntityDamageEvent event) {
        if (player == null || event == null) {
            return false;
        }
        if (!assassinExecutor.isInvulnerable(player) && !mageExecutor.isInvulnerable(player)) {
            return false;
        }
        EntityDamageEvent.DamageCause cause = event.getCause();
        if (cause == EntityDamageEvent.DamageCause.VOID
                || cause == EntityDamageEvent.DamageCause.SUICIDE
                || cause == EntityDamageEvent.DamageCause.KILL
                || cause == EntityDamageEvent.DamageCause.STARVATION
                || cause == EntityDamageEvent.DamageCause.DROWNING) {
            return false;
        }
        return event instanceof EntityDamageByEntityEvent
                || cause == EntityDamageEvent.DamageCause.PROJECTILE
                || cause == EntityDamageEvent.DamageCause.ENTITY_ATTACK
                || cause == EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK
                || cause == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION
                || cause == EntityDamageEvent.DamageCause.MAGIC
                || cause == EntityDamageEvent.DamageCause.SONIC_BOOM;
    }

    public boolean hasApexUltBuff(Player player) {
        if (player == null) {
            return false;
        }
        Long until = apexBuffUntilMs.get(player.getUniqueId());
        if (until == null) {
            return false;
        }
        if (until <= System.currentTimeMillis()) {
            apexBuffUntilMs.remove(player.getUniqueId(), until);
            return false;
        }
        return true;
    }

    private boolean hasDeadeyeBuff(Player player) {
        if (player == null) {
            return false;
        }
        Long until = deadeyeBuffUntilMs.get(player.getUniqueId());
        if (until == null) {
            return false;
        }
        if (until <= System.currentTimeMillis()) {
            deadeyeBuffUntilMs.remove(player.getUniqueId(), until);
            return false;
        }
        return true;
    }

    private void triggerDeadeye(Player player) {
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        deadeyeBuffUntilMs.put(id, now + 3_000L);
        long icdUntil = deadeyeIcdUntilMs.getOrDefault(id, 0L);
        if (now >= icdUntil) {
            deadeyeIcdUntilMs.put(id, now + 1_500L);
            cooldowns.reduceAll(id, 500L);
        }
    }

    public void grantPhantomCharge(Player player, long durationMs) {
        if (player == null || durationMs <= 0L) {
            return;
        }
        phantomChargeUntilMs.put(player.getUniqueId(), System.currentTimeMillis() + durationMs);
    }

    public boolean hasPhantomCharge(Player player) {
        if (player == null) {
            return false;
        }
        Long until = phantomChargeUntilMs.get(player.getUniqueId());
        if (until == null) {
            return false;
        }
        if (until <= System.currentTimeMillis()) {
            phantomChargeUntilMs.remove(player.getUniqueId(), until);
            return false;
        }
        return true;
    }

    private boolean consumePhantomCharge(Player player) {
        if (player == null) {
            return false;
        }
        Long until = phantomChargeUntilMs.remove(player.getUniqueId());
        return until != null && until > System.currentTimeMillis();
    }

    public void triggerPhantomFollowUp(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        CombatStats stats = statsService.stats(player);
        double base = WeaponPowerMath.weaponBase(player);
        Location center = player.getLocation();
        World world = center.getWorld();
        if (world == null) {
            return;
        }
        for (Entity entity : world.getNearbyEntities(center, 4.0, 4.0, 4.0)) {
            if (!isHostileTarget(player, entity)) {
                continue;
            }
            LivingEntity living = (LivingEntity) entity;
            if (living.getLocation().distanceSquared(center) > 16.0) {
                continue;
            }
            living.setNoDamageTicks(0);
            dealDirectCombatDamage(player, living, base, 0.7, ElementType.LIGHTNING, stats);
        }
        world.spawnParticle(Particle.ELECTRIC_SPARK, center.clone().add(0, 1.0, 0), 18, 1.4, 0.4, 1.4, 0.05);
        world.playSound(center, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 0.4f, 1.8f);
    }

    static long tierCooldownReductionMillis(String skillId, int tier) {
        if (skillId == null || tier < 2) {
            return 0L;
        }
        return switch (skillId) {
            case HunterSkills.BACKSTEP -> HunterTiers.backstepCooldownReductionMillis(tier);
            case CombatSkills.MAGE_BLINK,
                    CombatSkills.ASSASSIN_SMOKE,
                    CombatSkills.PRIEST_PURIFY -> 2_000L;
            default -> 0L;
        };
    }

    private record BackstepState(long expiry, int charges, double bonusPercent) {}

    private record VulnerabilityState(double bonusPercent, long expiryMs) {}

    private record NextHitBuffState(double bonusPercent, long expiryMs) {}

    private record Trap(UUID owner, Location location, long expiry, SkillItem item) {}

    private static final class Rain {
        private final UUID owner;
        private final Location center;
        private final long expiry;
        private final double radius;
        private final SkillItem item;
        private long lastTickAtMs;

        private Rain(UUID owner, Location center, long expiry, double radius, SkillItem item) {
            this.owner = owner;
            this.center = center;
            this.expiry = expiry;
            this.radius = radius;
            this.item = item;
        }

        UUID owner() {
            return owner;
        }

        Location center() {
            return center;
        }

        long expiry() {
            return expiry;
        }

        double radius() {
            return radius;
        }

        SkillItem item() {
            return item;
        }

        long lastTickAtMs() {
            return lastTickAtMs;
        }

        void lastTickAtMs(long lastTickAtMs) {
            this.lastTickAtMs = lastTickAtMs;
        }
    }
}
