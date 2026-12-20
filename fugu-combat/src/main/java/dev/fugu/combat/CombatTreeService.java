package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPassiveTree;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatXpCurve;
import dev.fugu.combat.core.RuneEffectAggregator;
import dev.fugu.combat.core.RuneEffectAggregator.RuneModifiers;
import dev.fugu.combat.core.RuneTreeRegistry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Manages the unified 29-node passive tree, lossless FuguRpg migration, respec, combat XP, and directional reach. */
public final class CombatTreeService {
    private static final double ATK06_FORWARD = 0.40d;
    private static final double ATK07_SWEEP = 0.35d;
    private static final double ATK07_MIN_ANGLE_DEG = 3.0d;
    private static final double ATK07_MAX_ANGLE_DEG = 18.0d;
    private static final long DIRECTIONAL_DEBOUNCE_MS = 250L;
    static final String STORE_PROTECTED_MESSAGE = "戦闘データの読み込み異常により保護中のため操作できません";

    public record ActionResult(boolean ok, String message) {
        public static ActionResult success(String message) {
            return new ActionResult(true, message);
        }

        public static ActionResult fail(String message) {
            return new ActionResult(false, message);
        }
    }

    private final PlayerCombatStore store;
    private final PassiveService passives;
    private final RpgTreeBridge rpgBridge;
    private final Map<UUID, Long> lastSwingMs = new ConcurrentHashMap<>();
    private final ThreadLocal<Boolean> swinging = ThreadLocal.withInitial(() -> false);
    private SoulService souls;
    private SkillService skillService;
    private NecroMinionManager minionManager;

    public CombatTreeService(
            PlayerCombatStore store, PassiveService passives, RpgTreeBridge rpgBridge) {
        this.store = store;
        this.passives = passives;
        this.rpgBridge = rpgBridge;
    }

    /** Whether the backing combat store loaded successfully (lazily loads once). */
    public boolean isStoreHealthy() {
        return store != null && store.ensureHealthy();
    }

    public void setSoulService(SoulService souls) {
        this.souls = souls;
    }

    public void setSkillService(SkillService skillService) {
        this.skillService = skillService;
    }

    public void setMinionManager(NecroMinionManager minionManager) {
        this.minionManager = minionManager;
    }

    public RuneModifiers activeModifiers(Player player) {
        return player == null ? RuneEffectAggregator.aggregate(Set.of(), Set.of()) : activeModifiers(player.getUniqueId());
    }

    public RuneModifiers activeModifiers(UUID playerId) {
        if (playerId == null) {
            return RuneEffectAggregator.aggregate(Set.of(), Set.of());
        }
        return RuneEffectAggregator.aggregate(store.getOrCreate(playerId));
    }

    public void syncAndMigrate(Player player) {
        if (player == null) {
            return;
        }
        syncAndMigrate(player.getUniqueId());
    }

    public void syncAndMigrate(UUID playerId) {
        if (playerId == null || !store.ensureHealthy()) {
            return;
        }
        CombatPlayer data = store.getOrCreate(playerId);
        boolean changed = false;

        if (!data.rpgMigrated() && rpgBridge != null && rpgBridge.isAttackTreeReady()) {
            Set<String> legacy = rpgBridge.legacyAttackUnlocks(playerId);
            for (String nodeId : legacy) {
                var node = CombatPassiveTree.byId(nodeId);
                if (node.isPresent() && data.unlockPassive(node.get().id())) {
                    changed = true;
                }
            }
            if (migrateLegacyAtkRunes(data)) {
                changed = true;
            }
            data.rpgMigrated(true);
            changed = true;
        }

        long liveXp =
                (rpgBridge != null && rpgBridge.isLifetimeXpReady())
                        ? rpgBridge.liveLifetimeXp(playerId)
                        : 0L;
        long mergedLifetime = Math.max(data.migratedLifetimeXp(), liveXp);
        if (mergedLifetime != data.migratedLifetimeXp()) {
            data.migratedLifetimeXp(mergedLifetime);
            changed = true;
        }
        long mergedLifeXp = Math.max(data.lifeXp(), liveXp);
        if (mergedLifeXp != data.lifeXp()) {
            data.lifeXp(mergedLifeXp);
            changed = true;
        }

        int total =
                CombatXpCurve.totalSp(
                        CombatXpCurve.DEFAULT_BASE_SP, mergedLifetime, data.combatXp());
        int spent = CombatPassiveTree.spentSp(data.passives());
        int avail = Math.max(0, total - spent);
        if (data.passivePoints() != avail) {
            data.passivePoints(avail);
            changed = true;
        }
        if (changed) {
            store.save(data);
        }
    }

    public int totalSp(Player player) {
        return player == null ? 0 : totalSp(player.getUniqueId());
    }

    public int totalSp(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        boolean storeHealthy = store.ensureHealthy();
        CombatPlayer data = store.getOrCreate(playerId);
        long liveXp =
                (rpgBridge != null && rpgBridge.isLifetimeXpReady())
                        ? rpgBridge.liveLifetimeXp(playerId)
                        : 0L;
        long lifetime = Math.max(data.migratedLifetimeXp(), liveXp);
        if (storeHealthy && lifetime != data.migratedLifetimeXp()) {
            data.migratedLifetimeXp(lifetime);
            store.save(data);
        }
        return CombatXpCurve.totalSp(CombatXpCurve.DEFAULT_BASE_SP, lifetime, data.combatXp());
    }

    public int spentSp(Player player) {
        return player == null ? 0 : spentSp(player.getUniqueId());
    }

    public int spentSp(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        return CombatPassiveTree.spentSp(store.getOrCreate(playerId).passives());
    }

    public int availableSp(Player player) {
        return player == null ? 0 : availableSp(player.getUniqueId());
    }

    public int availableSp(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        boolean storeHealthy = store.ensureHealthy();
        CombatPlayer data = store.getOrCreate(playerId);
        int avail = Math.max(0, totalSp(playerId) - spentSp(playerId));
        if (storeHealthy && data.passivePoints() != avail) {
            data.passivePoints(avail);
            store.save(data);
        }
        return avail;
    }

    public ActionResult unlock(Player player, String nodeId) {
        if (player == null) {
            return ActionResult.fail("プレイヤー不在");
        }
        ActionResult result = unlock(player.getUniqueId(), nodeId);
        if (result.ok() && passives != null) {
            passives.apply(player);
        }
        return result;
    }

    public ActionResult unlock(UUID playerId, String nodeId) {
        if (playerId == null) {
            return ActionResult.fail("プレイヤー不在");
        }
        if (!store.ensureHealthy()) {
            return ActionResult.fail(STORE_PROTECTED_MESSAGE);
        }
        syncAndMigrate(playerId);
        CombatPlayer data = store.getOrCreate(playerId);
        int avail = availableSp(playerId);
        CombatPassiveTree.UnlockCheck check =
                CombatPassiveTree.canUnlock(data.passives(), nodeId, avail);
        if (!check.ok()) {
            return ActionResult.fail(check.message());
        }
        CombatPassiveTree.Node node = check.node();
        data.unlockPassive(node.id());
        int nextAvail = Math.max(0, totalSp(playerId) - CombatPassiveTree.spentSp(data.passives()));
        data.passivePoints(nextAvail);
        store.save(data);
        return ActionResult.success(node.name() + " を習得しました (残りSP: " + nextAvail + ")");
    }

    public ActionResult respec(Player player, boolean inCombat) {
        if (player == null) {
            return ActionResult.fail("プレイヤー不在");
        }
        ActionResult result = respec(player.getUniqueId(), inCombat);
        if (result.ok()) {
            if (passives != null) {
                passives.apply(player);
            }
            if (souls != null) {
                CombatPlayer data = store.getOrCreate(player);
                data.souls(Math.min(data.souls(), souls.cap(player)));
                store.save(data);
            }
        }
        return result;
    }

    public ActionResult respec(UUID playerId, boolean inCombat) {
        if (playerId == null) {
            return ActionResult.fail("プレイヤー不在");
        }
        if (!store.ensureHealthy()) {
            return ActionResult.fail(STORE_PROTECTED_MESSAGE);
        }
        if (inCombat) {
            return ActionResult.fail("戦闘中はリスペックできません");
        }
        syncAndMigrate(playerId);
        CombatPlayer data = store.getOrCreate(playerId);
        int refunded = CombatPassiveTree.spentSp(data.passives());
        data.clearPassives();
        int total = totalSp(playerId);
        data.passivePoints(total);
        store.save(data);
        if (skillService != null) {
            skillService.clear(playerId);
        }
        return ActionResult.success(
                "パッシブを全てリセットしました (返還SP: " + refunded + " / 利用可能SP: " + total + ")");
    }

    public int grantCombatXp(Player player, long xp, String source) {
        if (player == null || xp <= 0L) {
            return 0;
        }
        int beforePoolSp = combatPoolTotalSp(player.getUniqueId());
        grantCombatXp(player.getUniqueId(), xp);
        int afterPoolSp = combatPoolTotalSp(player.getUniqueId());
        int gainedPoolSp = Math.max(0, afterPoolSp - beforePoolSp);
        if (gainedPoolSp > 0) {
            String tag = (source == null || source.isBlank()) ? "戦闘" : source;
            player.sendMessage(
                    "§a[戦闘XP] +"
                            + xp
                            + " ("
                            + tag
                            + ") → 戦闘SP +"
                            + gainedPoolSp
                            + "！ (/runes)");
        }
        return gainedPoolSp;
    }

    /**
     * Idempotently migrates legacy ATK01..11 passives into valid prerequisite-complete
     * combat rune chains from combat_core and ensures combatXp covers spent SP.
     */
    public static boolean migrateLegacyAtkRunes(CombatPlayer data) {
        if (data == null) {
            return false;
        }
        List<String> targets = new ArrayList<>();
        if (data.hasPassive("ATK01")) {
            targets.add("g_c_atk1");
        }
        if (data.hasPassive("ATK02")) {
            targets.add("g_c_atk2");
        }
        if (data.hasPassive("ATK03")) {
            targets.add("g_c_reach1");
        }
        if (data.hasPassive("ATK08")) {
            targets.add("g_c_crit1");
        }
        if (data.hasPassive("ATK09")) {
            targets.add("g_c_boss");
        }
        if (data.hasPassive("ATK10") || data.hasPassive("ATK11")) {
            targets.add("g_c_undead");
        }
        if (targets.isEmpty()) {
            return false;
        }
        boolean changed = false;
        for (String target : targets) {
            ChainResult chain = bestChainTo(target, data.globalRunes(), new HashMap<>(), new HashSet<>());
            if (chain == null) {
                continue;
            }
            for (String runeId : chain.nodes()) {
                if (data.unlockGlobalRune(runeId)) {
                    changed = true;
                }
            }
        }
        if (changed) {
            int spent = RuneTreeRegistry.spentSp(
                    data.globalRunes(), RuneTreeRegistry.Pool.COMBAT, null);
            if (spent > CombatXpCurve.combatPoolTotalSp(data.combatXp())) {
                long xp = data.combatXp();
                while (CombatXpCurve.combatPoolTotalSp(xp) < spent
                        && CombatXpCurve.combatPoolTotalSp(xp) < CombatXpCurve.MAX_COMBAT_POOL_SP) {
                    xp = xp < 20_000L ? Math.max(200L, xp + 100L) : xp + 5_000L;
                }
                data.combatXp(xp);
            }
        }
        return changed;
    }

    private record ChainResult(int extraSp, List<String> nodes) {}

    private static ChainResult bestChainTo(
            String nodeId,
            Set<String> alreadyUnlocked,
            Map<String, ChainResult> memo,
            Set<String> visiting) {
        if (alreadyUnlocked.contains(nodeId)) {
            return new ChainResult(0, List.of());
        }
        ChainResult cached = memo.get(nodeId);
        if (cached != null) {
            return cached;
        }
        RuneTreeRegistry.RuneNode node = RuneTreeRegistry.byId(nodeId).orElse(null);
        if (node == null
                || node.tier() == RuneTreeRegistry.NodeTier.CORE
                || node.pool() != RuneTreeRegistry.Pool.COMBAT) {
            return null;
        }
        if (!visiting.add(nodeId)) {
            return null;
        }
        ChainResult bestParent = null;
        for (String req : node.requiresAny()) {
            ChainResult candidate = bestChainTo(req, alreadyUnlocked, memo, visiting);
            if (candidate != null
                    && (bestParent == null || candidate.extraSp() < bestParent.extraSp())) {
                bestParent = candidate;
            }
        }
        visiting.remove(nodeId);
        if (bestParent == null) {
            return null;
        }
        List<String> chain = new ArrayList<>(bestParent.nodes().size() + 1);
        chain.addAll(bestParent.nodes());
        chain.add(node.id());
        ChainResult result = new ChainResult(bestParent.extraSp() + node.costSp(), List.copyOf(chain));
        memo.put(nodeId, result);
        return result;
    }

    public int grantCombatXp(UUID playerId, long xp) {
        if (playerId == null || xp <= 0L) {
            return 0;
        }
        if (!store.ensureHealthy()) {
            return 0;
        }
        CombatPlayer data = store.getOrCreate(playerId);
        int beforeTotal = totalSp(playerId);
        data.addCombatXp(xp);
        int afterTotal = totalSp(playerId);
        int gainedSp = Math.max(0, afterTotal - beforeTotal);
        int avail = Math.max(0, afterTotal - CombatPassiveTree.spentSp(data.passives()));
        data.passivePoints(avail);
        store.save(data);
        return gainedSp;
    }

    /** Executes ATK06 (forward poke) or ATK07 (thin sweep) directional melee reach. */
    public boolean tryDirectionalReachSwing(Player player) {
        if (player == null || !player.isOnline() || Boolean.TRUE.equals(swinging.get())) {
            return false;
        }
        Set<String> unlocked = store.getOrCreate(player).passives();
        boolean has06 = unlocked.contains("ATK06");
        boolean has07 = unlocked.contains("ATK07");
        if (!has06 && !has07) {
            return false;
        }
        if (player.getAttackCooldown() < 0.85f) {
            return false;
        }
        long now = System.currentTimeMillis();
        Long prev = lastSwingMs.get(player.getUniqueId());
        if (prev != null && now - prev < DIRECTIONAL_DEBOUNCE_MS) {
            return false;
        }
        lastSwingMs.put(player.getUniqueId(), now);

        AttributeInstance rangeInst = player.getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
        double reach = rangeInst != null ? rangeInst.getValue() : 3.0d;
        double maxDist = reach + (has06 ? ATK06_FORWARD : 0.0d);
        double raySize = has07 ? ATK07_SWEEP : 0.05d;

        Location eye = player.getEyeLocation();
        Vector dir = eye.getDirection().normalize();

        RayTraceResult blockHit =
                player.getWorld()
                        .rayTraceBlocks(eye, dir, maxDist, FluidCollisionMode.NEVER, true);
        double blockLimit =
                blockHit != null
                        ? blockHit.getHitPosition().distance(eye.toVector())
                        : maxDist;

        double traceDist = Math.min(maxDist, blockLimit);
        if (traceDist <= 0.05d) {
            return false;
        }

        RayTraceResult entityHit =
                player.getWorld()
                        .rayTraceEntities(
                                eye,
                                dir,
                                traceDist,
                                raySize,
                                e ->
                                        e instanceof LivingEntity
                                                && !(e instanceof Player)
                                                && e != player
                                                && e.isValid()
                                                && !e.isDead()
                                                && !e.getScoreboardTags().contains(NecroMinionManager.TAG_MINION)
                                                && !PetTargetGuard.isProtectedPet(e)
                                                && (!(e instanceof ArmorStand)
                                                        || e.getScoreboardTags().contains(TrainingDummyService.TAG_DUMMY)));
        if (entityHit == null || !(entityHit.getHitEntity() instanceof LivingEntity living)) {
            return false;
        }

        double dist = eye.toVector().distance(entityHit.getHitPosition());
        if (has06 && dist > reach - 0.02d) {
            swingAttack(player, living);
            return true;
        }
        if (has07 && dist <= reach + 0.02d) {
            Vector toHit = entityHit.getHitPosition().clone().subtract(eye.toVector());
            if (toHit.lengthSquared() < 1.0e-6) {
                return false;
            }
            double angleDeg = Math.toDegrees(dir.angle(toHit));
            if (angleDeg >= ATK07_MIN_ANGLE_DEG && angleDeg <= ATK07_MAX_ANGLE_DEG) {
                swingAttack(player, living);
                return true;
            }
        }
        return false;
    }

    private void swingAttack(Player player, LivingEntity living) {
        swinging.set(true);
        try {
            player.attack(living);
        } finally {
            swinging.remove();
        }
    }

    public void clear(UUID playerId) {
        if (playerId != null) {
            lastSwingMs.remove(playerId);
        }
    }

    // --- 3-Pool Radial Rune System (B-136) ---

    public int combatPoolTotalSp(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        return CombatXpCurve.combatPoolTotalSp(store.getOrCreate(playerId).combatXp());
    }

    public int combatPoolSpentSp(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        return RuneTreeRegistry.spentSp(
                store.getOrCreate(playerId).globalRunes(), RuneTreeRegistry.Pool.COMBAT, null);
    }

    public int combatPoolAvailableSp(UUID playerId) {
        return Math.max(0, combatPoolTotalSp(playerId) - combatPoolSpentSp(playerId));
    }

    public int lifePoolTotalSp(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        boolean storeHealthy = store.ensureHealthy();
        CombatPlayer data = store.getOrCreate(playerId);
        long liveXp =
                (rpgBridge != null && rpgBridge.isLifetimeXpReady())
                        ? rpgBridge.liveLifetimeXp(playerId)
                        : 0L;
        long merged = Math.max(data.lifeXp(), liveXp);
        if (storeHealthy && merged != data.lifeXp()) {
            data.lifeXp(merged);
            store.save(data);
        }
        return CombatXpCurve.lifePoolTotalSp(merged);
    }

    public int lifePoolSpentSp(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        return RuneTreeRegistry.spentSp(
                store.getOrCreate(playerId).globalRunes(), RuneTreeRegistry.Pool.LIFE, null);
    }

    public int lifePoolAvailableSp(UUID playerId) {
        return Math.max(0, lifePoolTotalSp(playerId) - lifePoolSpentSp(playerId));
    }

    public int jobPoolTotalSp(UUID playerId, CombatJob job) {
        if (playerId == null || job == null) {
            return 0;
        }
        return CombatXpCurve.jobPoolTotalSp(store.getOrCreate(playerId).jobXp(job));
    }

    public int jobPoolSpentSp(UUID playerId, CombatJob job) {
        if (playerId == null || job == null) {
            return 0;
        }
        return RuneTreeRegistry.spentSp(
                store.getOrCreate(playerId).jobRunes(job), RuneTreeRegistry.Pool.JOB, job);
    }

    public int jobPoolAvailableSp(UUID playerId, CombatJob job) {
        return Math.max(0, jobPoolTotalSp(playerId, job) - jobPoolSpentSp(playerId, job));
    }

    public int grantLifeXp(Player player, long amount) {
        if (player == null || amount <= 0L) {
            return 0;
        }
        RuneModifiers mods = activeModifiers(player);
        double mult = 1.0 + Math.max(0, mods.lifeXpBonusPct()) / 100.0;
        long scaled = Math.max(1L, Math.round(amount * mult));
        int gainedSp = grantLifeXp(player.getUniqueId(), scaled);
        if (gainedSp > 0) {
            player.sendMessage("§a[生活XP] +" + scaled + " → 生活SP +" + gainedSp + "！ (/runes)");
        }
        return gainedSp;
    }

    public int grantLifeXp(UUID playerId, long amount) {
        if (playerId == null || amount <= 0L) {
            return 0;
        }
        if (!store.ensureHealthy()) {
            return 0;
        }
        int beforeTotal = lifePoolTotalSp(playerId);
        CombatPlayer data = store.getOrCreate(playerId);
        data.addLifeXp(amount);
        store.save(data);
        int afterTotal = lifePoolTotalSp(playerId);
        return Math.max(0, afterTotal - beforeTotal);
    }

    public int grantJobXp(Player player, CombatJob job, long amount) {
        if (player == null || job == null || amount <= 0L) {
            return 0;
        }
        int gainedSp = grantJobXp(player.getUniqueId(), job, amount);
        if (gainedSp > 0) {
            player.sendMessage("§b[" + job.display() + "XP] +" + amount + " → ジョブSP +" + gainedSp + "！ (/runes)");
        }
        return gainedSp;
    }

    public int grantJobXp(UUID playerId, CombatJob job, long amount) {
        if (playerId == null || job == null || amount <= 0L) {
            return 0;
        }
        if (!store.ensureHealthy()) {
            return 0;
        }
        int beforeTotal = jobPoolTotalSp(playerId, job);
        CombatPlayer data = store.getOrCreate(playerId);
        data.addJobXp(job, amount);
        store.save(data);
        int afterTotal = jobPoolTotalSp(playerId, job);
        return Math.max(0, afterTotal - beforeTotal);
    }

    public ActionResult unlockRune(Player player, String nodeId) {
        if (player == null) {
            return ActionResult.fail("プレイヤー不在");
        }
        ActionResult result = unlockRune(player.getUniqueId(), nodeId);
        if (result.ok()) {
            if (passives != null) {
                passives.apply(player);
            }
            if (minionManager != null) {
                minionManager.trimToCap(player);
            }
        }
        return result;
    }

    public ActionResult unlockRune(UUID playerId, String nodeId) {
        if (playerId == null) {
            return ActionResult.fail("プレイヤー不在");
        }
        if (!store.ensureHealthy()) {
            return ActionResult.fail(STORE_PROTECTED_MESSAGE);
        }
        syncAndMigrate(playerId);
        RuneTreeRegistry.RuneNode node = RuneTreeRegistry.byId(nodeId).orElse(null);
        if (node == null) {
            return ActionResult.fail("不明なルーンノード: " + nodeId);
        }
        if (node.tier() == RuneTreeRegistry.NodeTier.CORE || node.pool() == RuneTreeRegistry.Pool.CORE) {
            return ActionResult.fail("コアは最初から解放済みです");
        }
        CombatPlayer data = store.getOrCreate(playerId);
        Set<String> unlockedSet;
        int avail;
        if (node.pool() == RuneTreeRegistry.Pool.COMBAT) {
            unlockedSet = data.globalRunes();
            avail = combatPoolAvailableSp(playerId);
        } else if (node.pool() == RuneTreeRegistry.Pool.LIFE) {
            unlockedSet = data.globalRunes();
            avail = lifePoolAvailableSp(playerId);
        } else if (node.pool() == RuneTreeRegistry.Pool.JOB && node.job() != null) {
            unlockedSet = data.jobRunes(node.job());
            avail = jobPoolAvailableSp(playerId, node.job());
        } else {
            return ActionResult.fail("不正なルーンプールです");
        }
        RuneTreeRegistry.UnlockCheck check = RuneTreeRegistry.canUnlock(unlockedSet, node.id(), avail);
        if (!check.ok()) {
            return ActionResult.fail(check.message());
        }
        if (node.pool() == RuneTreeRegistry.Pool.JOB) {
            data.unlockJobRune(node.job(), node.id());
        } else {
            data.unlockGlobalRune(node.id());
        }
        store.save(data);
        int nextAvail = switch (node.pool()) {
            case COMBAT -> combatPoolAvailableSp(playerId);
            case LIFE -> lifePoolAvailableSp(playerId);
            case JOB -> jobPoolAvailableSp(playerId, node.job());
            case CORE -> 0;
        };
        return ActionResult.success("「" + node.name() + "」を解放＆装備しました (残りSP: " + nextAvail + ")");
    }

    public ActionResult toggleRuneEquip(Player player, String nodeId, boolean inCombat) {
        if (player == null) {
            return ActionResult.fail("プレイヤー不在");
        }
        ActionResult result = toggleRuneEquip(player.getUniqueId(), nodeId, inCombat);
        if (result.ok()) {
            if (passives != null) {
                passives.apply(player);
            }
            if (minionManager != null) {
                minionManager.trimToCap(player);
            }
            if (souls != null) {
                CombatPlayer data = store.getOrCreate(player);
                data.souls(Math.min(data.souls(), souls.cap(player)));
                store.save(data);
            }
        }
        return result;
    }

    public ActionResult toggleRuneEquip(UUID playerId, String nodeId, boolean inCombat) {
        if (playerId == null) {
            return ActionResult.fail("プレイヤー不在");
        }
        if (!store.ensureHealthy()) {
            return ActionResult.fail(STORE_PROTECTED_MESSAGE);
        }
        if (inCombat) {
            return ActionResult.fail("戦闘中はルーンの装備切替ができません");
        }
        RuneTreeRegistry.RuneNode node = RuneTreeRegistry.byId(nodeId).orElse(null);
        if (node == null) {
            return ActionResult.fail("不明なルーンノード: " + nodeId);
        }
        if (node.tier() == RuneTreeRegistry.NodeTier.CORE || node.pool() == RuneTreeRegistry.Pool.CORE) {
            return ActionResult.fail("コアは外せません");
        }
        CombatPlayer data = store.getOrCreate(playerId);
        boolean equipped;
        if (node.pool() == RuneTreeRegistry.Pool.JOB && node.job() != null) {
            if (!data.hasJobRune(node.job(), node.id())) {
                return ActionResult.fail("未解放のルーンです");
            }
            equipped = data.toggleJobRuneEquipped(node.job(), node.id());
        } else {
            if (!data.hasGlobalRune(node.id())) {
                return ActionResult.fail("未解放のルーンです");
            }
            equipped = data.toggleGlobalRuneEquipped(node.id());
        }
        store.save(data);
        return ActionResult.success(
                equipped ? "「" + node.name() + "」を装備しました" : "「" + node.name() + "」の装備を外しました");
    }

    public ActionResult respecRunePool(
            Player player, RuneTreeRegistry.Pool pool, CombatJob job, boolean inCombat) {
        if (player == null) {
            return ActionResult.fail("プレイヤー不在");
        }
        ActionResult result = respecRunePool(player.getUniqueId(), pool, job, inCombat);
        if (result.ok()) {
            if (passives != null) {
                passives.apply(player);
            }
            if (minionManager != null) {
                minionManager.trimToCap(player);
            }
            if (souls != null) {
                CombatPlayer data = store.getOrCreate(player);
                data.souls(Math.min(data.souls(), souls.cap(player)));
                store.save(data);
            }
        }
        return result;
    }

    public ActionResult respecRunePool(
            UUID playerId, RuneTreeRegistry.Pool pool, CombatJob job, boolean inCombat) {
        if (playerId == null) {
            return ActionResult.fail("プレイヤー不在");
        }
        if (!store.ensureHealthy()) {
            return ActionResult.fail(STORE_PROTECTED_MESSAGE);
        }
        if (inCombat) {
            return ActionResult.fail("戦闘中はリスペックできません");
        }
        if (pool == null || pool == RuneTreeRegistry.Pool.CORE) {
            return ActionResult.fail("無効なルーンプールです");
        }
        syncAndMigrate(playerId);
        CombatPlayer data = store.getOrCreate(playerId);
        switch (pool) {
            case COMBAT -> {
                int refunded = combatPoolSpentSp(playerId);
                data.clearGlobalCombatRunes();
                store.save(data);
                return ActionResult.success(
                        "戦闘ルーンをリセットしました (返還SP: " + refunded + " / 利用可能SP: " + combatPoolTotalSp(playerId) + ")");
            }
            case LIFE -> {
                int refunded = lifePoolSpentSp(playerId);
                data.clearGlobalLifeRunes();
                store.save(data);
                return ActionResult.success(
                        "生活ルーンをリセットしました (返還SP: " + refunded + " / 利用可能SP: " + lifePoolTotalSp(playerId) + ")");
            }
            case JOB -> {
                CombatJob targetJob = job != null ? job : data.job();
                if (targetJob == null) {
                    return ActionResult.fail("ジョブが未選択です");
                }
                int refunded = jobPoolSpentSp(playerId, targetJob);
                data.resetJobRunes(targetJob);
                store.save(data);
                return ActionResult.success(
                        targetJob.display()
                                + "ルーンをリセットしました (返還SP: "
                                + refunded
                                + " / 利用可能SP: "
                                + jobPoolTotalSp(playerId, targetJob)
                                + ")");
            }
            default -> {
                return ActionResult.fail("無効なルーンプールです");
            }
        }
    }
}
