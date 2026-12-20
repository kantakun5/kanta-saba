package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.DropTable;
import dev.fugu.combat.core.ParticipationRules;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatRoll;
import dev.fugu.combat.core.StoredSkill;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Tracks per-mob player damage and pays every eligible participant directly into virtual storage. */
public final class CombatParticipationService implements Listener {
    private static final long LEDGER_TTL_MS = 5L * 60L * 1000L;
    private static final long HUNT_BOSS_COMBAT_XP = 600L;
    private static final int HUNT_BOSS_BONUS_PROOFS = 3;

    enum DropPlacement {
        VIRTUAL_STORAGE,
        FALLBACK_MAIL_OR_INVENTORY,
        FAILED
    }

    private final JavaPlugin plugin;
    private final CombatConfig config;
    private final PlayerCombatStore store;
    private final CombatRewards rewards;
    private final Map<UUID, Map<UUID, Double>> damageByMob = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastHitMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> settledHuntBosses = new ConcurrentHashMap<>();
    private CombatTreeService treeService;
    private MailboxRewards mailbox;
    private SkillItemFactory itemFactory;
    private BukkitTask cleanupTask;

    public CombatParticipationService(
            JavaPlugin plugin,
            CombatConfig config,
            PlayerCombatStore store,
            CombatRewards rewards) {
        this.plugin = plugin;
        this.config = config;
        this.store = store;
        this.rewards = rewards;
    }

    public void setTreeService(CombatTreeService treeService) {
        this.treeService = treeService;
    }

    public void setMailbox(MailboxRewards mailbox) {
        this.mailbox = mailbox;
    }

    public void setItemFactory(SkillItemFactory itemFactory) {
        this.itemFactory = itemFactory;
    }

    public void start() {
        if (cleanupTask == null) {
            cleanupTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::cleanup, 1200L, 1200L);
        }
    }

    public void stop() {
        if (cleanupTask != null) {
            cleanupTask.cancel();
            cleanupTask = null;
        }
        damageByMob.clear();
        lastHitMs.clear();
        settledHuntBosses.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof LivingEntity victim)) {
            return;
        }
        if (!isRewardedMob(victim)) {
            return;
        }
        Player player = resolvePlayer(event.getDamager());
        if (player == null || player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        double amount =
                ParticipationRules.cappedDamage(
                        victim.getHealth(), victim.getAbsorptionAmount(), event.getFinalDamage());
        if (amount <= 0.0) {
            return;
        }
        damageByMob
                .computeIfAbsent(victim.getUniqueId(), ignored -> new ConcurrentHashMap<>())
                .merge(player.getUniqueId(), amount, Double::sum);
        lastHitMs.put(victim.getUniqueId(), System.currentTimeMillis());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        LivingEntity victim = event.getEntity();
        if (!isRewardedMob(victim)) {
            return;
        }
        UUID mobId = victim.getUniqueId();
        if (settledHuntBosses.containsKey(mobId)) {
            damageByMob.remove(mobId);
            lastHitMs.remove(mobId);
            return;
        }
        Map<UUID, Double> ledger = damageByMob.remove(mobId);
        lastHitMs.remove(mobId);
        if (ledger == null || ledger.isEmpty()) {
            return;
        }
        double maxHealth = maxHealthOf(victim);
        List<UUID> eligible = new ArrayList<>();
        for (Map.Entry<UUID, Double> entry : ledger.entrySet()) {
            if (ParticipationRules.eligible(
                    entry.getValue(), maxHealth, config.participationMinPercent())) {
                eligible.add(entry.getKey());
            }
        }
        if (eligible.isEmpty()) {
            return;
        }
        DropTable.Source source = isBossOrLeader(victim) ? DropTable.Source.BOSS : DropTable.Source.ELITE;
        Set<String> tags = victim.getScoreboardTags();
        boolean huntBoss = tags.contains("fugu_hunt_boss");
        long combatXp;
        int bonusProofs;
        if (huntBoss) {
            combatXp = HUNT_BOSS_COMBAT_XP;
            bonusProofs = HUNT_BOSS_BONUS_PROOFS;
        } else if (tags.contains("fugu_elite_leader")) {
            combatXp = 250L;
            bonusProofs = 1;
        } else if (tags.contains(CrazyEliteService.TAG_BUFFED)) {
            combatXp = 80L;
            bonusProofs = config.crazyBonusProofs();
        } else {
            combatXp = 0L;
            bonusProofs = 0;
        }
        if (huntBoss && settledHuntBosses.putIfAbsent(mobId, System.currentTimeMillis()) != null) {
            damageByMob.remove(mobId);
            lastHitMs.remove(mobId);
            return;
        }
        boolean grantCoins = !huntBoss;
        boolean guaranteedSkill = huntBoss && config.huntGuaranteedBossSkill();
        for (UUID playerId : eligible) {
            pay(playerId, mobId, source, combatXp, bonusProofs, grantCoins, guaranteedSkill);
        }
    }

    /**
     * Pays Combat XP, proofs, and boss skill drops when a Hunt boss encounter finishes in defeat
     * (including scripted death clips where vanilla EntityDeathEvent is cancelled). HuntRewards owns
     * Hunt coin payouts, so Combat coins are never double-issued here.
     */
    public void onHuntBossDefeated(UUID bossId, LivingEntity boss, List<UUID> huntEligiblePlayers) {
        if (bossId == null || settledHuntBosses.putIfAbsent(bossId, System.currentTimeMillis()) != null) {
            return;
        }
        Map<UUID, Double> ledger = damageByMob.remove(bossId);
        lastHitMs.remove(bossId);
        Set<UUID> eligible = new LinkedHashSet<>();
        if (ledger != null && !ledger.isEmpty()) {
            double maxHealth = boss == null ? 400.0 : maxHealthOf(boss);
            for (Map.Entry<UUID, Double> entry : ledger.entrySet()) {
                if (ParticipationRules.eligible(
                        entry.getValue(), maxHealth, config.participationMinPercent())) {
                    eligible.add(entry.getKey());
                }
            }
        }
        if (huntEligiblePlayers != null) {
            for (UUID playerId : huntEligiblePlayers) {
                if (playerId != null) {
                    eligible.add(playerId);
                }
            }
        }
        if (eligible.isEmpty()) {
            return;
        }
        boolean guaranteedSkill = config.huntGuaranteedBossSkill();
        for (UUID playerId : eligible) {
            pay(
                    playerId,
                    bossId,
                    DropTable.Source.BOSS,
                    HUNT_BOSS_COMBAT_XP,
                    HUNT_BOSS_BONUS_PROOFS,
                    false,
                    guaranteedSkill);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRemove(EntityRemoveEvent event) {
        // BUG-033: never wipe participation ledger on chunk unload.
        if (event.getCause() == EntityRemoveEvent.Cause.UNLOAD) {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity living)) {
            return;
        }
        if (isRewardedMob(living)) {
            damageByMob.remove(living.getUniqueId());
            lastHitMs.remove(living.getUniqueId());
        }
    }

    private void pay(
            UUID playerId,
            UUID mobId,
            DropTable.Source source,
            long combatXp,
            int bonusProofs,
            boolean grantCoins,
            boolean guaranteedSkill) {
        boolean storeHealthy = store.ensureHealthy();
        CombatPlayer data = store.getOrCreate(playerId);
        int coins =
                grantCoins
                        ? config.coinMin()
                                + ThreadLocalRandom.current()
                                        .nextInt(config.coinMax() - config.coinMin() + 1)
                        : 0;
        boolean coinDispatched = false;
        if (grantCoins && coins > 0 && rewards != null) {
            coinDispatched =
                    rewards.grantCoins(
                            playerId, coins, "combat:crazy:" + mobId + ":" + playerId + ":coins");
        }
        // Degraded combat store: never mutate unsaved state and never report unsaved rewards.
        // Coin rewards go through the Core currency ledger, so they still run as before.
        int effectiveBonusProofs = storeHealthy ? bonusProofs : 0;
        long effectiveCombatXp = storeHealthy ? combatXp : 0L;
        if (storeHealthy && bonusProofs > 0) {
            data.addProofs(bonusProofs);
        }
        int gainedSp =
                (storeHealthy && combatXp > 0L && treeService != null)
                        ? treeService.grantCombatXp(playerId, combatXp)
                        : 0;
        int gainedJobSp =
                (storeHealthy && combatXp > 0L && treeService != null && data.job() != null)
                        ? treeService.grantJobXp(playerId, data.job(), combatXp)
                        : 0;

        boolean forced = DropTable.pityReached(data.pity(), config.pity());
        boolean drop =
                guaranteedSkill
                        || forced
                        || ThreadLocalRandom.current().nextDouble() < config.dropChance();
        boolean preservePityOnGuaranteed = guaranteedSkill;
        Rarity droppedRarity = null;
        SkillDefinition droppedDefinition = null;
        DropPlacement placement = null;
        if (drop) {
            var rng = ThreadLocalRandom.current();
            Rarity rarity = DropTable.rollRarity(source, rng);
            if (forced && !guaranteedSkill && rarity == Rarity.COMMON) {
                rarity = Rarity.RARE;
            }
            int level =
                    source == DropTable.Source.BOSS
                            ? DropTable.rollSkillLevel(source, rng)
                            : config.skillLevelMin()
                                    + rng.nextInt(config.skillLevelMax() - config.skillLevelMin() + 1);
            boolean ult =
                    DropTable.rollUltimate(source, rng)
                            || (source == DropTable.Source.ELITE && rng.nextInt(100) < 5);
            CombatJob dropJob = data.job() == null ? CombatJob.HUNTER : data.job();
            List<SkillDefinition> regular = CombatSkills.regularForJob(dropJob);
            SkillDefinition definition =
                    ult
                            ? CombatSkills.ultForJob(dropJob)
                                    .orElseGet(() -> regular.get(rng.nextInt(regular.size())))
                            : regular.get(rng.nextInt(regular.size()));
            SkillItem item =
                    new SkillItem(
                            definition.id(),
                            level,
                            rarity,
                            rarity.uniqueTier(),
                            StatRoll.roll(rarity, rng));
            droppedRarity = rarity;
            droppedDefinition = definition;
            if (storeHealthy) {
                placement =
                        grantDroppedSkill(
                                data,
                                item,
                                config.virtualStorageCap(),
                                rolled -> deliverFallback(playerId, mobId, rolled),
                                preservePityOnGuaranteed);
            } else {
                // Degraded store: skip virtual storage entirely and only try the durable
                // mailbox/inventory fallback; pity is left untouched either way.
                placement =
                        deliverFallback(playerId, mobId, item)
                                ? DropPlacement.FALLBACK_MAIL_OR_INVENTORY
                                : DropPlacement.FAILED;
            }
        } else if (storeHealthy) {
            data.incrementPity();
        }
        if (storeHealthy) {
            store.save(data);
            store.flush();
        }

        Player player = Bukkit.getServer() != null ? Bukkit.getPlayer(playerId) : null;
        if (player != null && player.isOnline()) {
            List<String> parts =
                    buildRewardParts(
                            coins,
                            coinDispatched,
                            effectiveCombatXp,
                            gainedSp,
                            gainedJobSp,
                            effectiveBonusProofs,
                            placement,
                            droppedRarity,
                            droppedDefinition,
                            storeHealthy);
            if (!parts.isEmpty()) {
                player.sendMessage("§6[Combat] 参加報酬: " + String.join(" / ", parts));
            }
        }
    }

    static List<String> buildRewardParts(
            int coins,
            boolean coinDispatched,
            long combatXp,
            int gainedSp,
            int gainedJobSp,
            int bonusProofs,
            DropPlacement placement,
            Rarity droppedRarity,
            SkillDefinition droppedDefinition) {
        return buildRewardParts(
                coins,
                coinDispatched,
                combatXp,
                gainedSp,
                gainedJobSp,
                bonusProofs,
                placement,
                droppedRarity,
                droppedDefinition,
                true);
    }

    static List<String> buildRewardParts(
            int coins,
            boolean coinDispatched,
            long combatXp,
            int gainedSp,
            int gainedJobSp,
            int bonusProofs,
            DropPlacement placement,
            Rarity droppedRarity,
            SkillDefinition droppedDefinition,
            boolean storeHealthy) {
        List<String> parts = new ArrayList<>();
        if (coinDispatched && coins > 0) {
            parts.add("コイン " + coins);
        }
        if (combatXp > 0L) {
            StringBuilder xpPart = new StringBuilder("戦闘XP +").append(combatXp);
            if (gainedSp > 0) {
                xpPart.append(" (SP +").append(gainedSp).append("！)");
            }
            if (gainedJobSp > 0) {
                xpPart.append(" (職SP +").append(gainedJobSp).append("！)");
            }
            parts.add(xpPart.toString());
        }
        if (bonusProofs > 0) {
            parts.add("狩人の証 +" + bonusProofs);
        }
        if (placement == DropPlacement.VIRTUAL_STORAGE
                && droppedRarity != null
                && droppedDefinition != null) {
            parts.add(
                    "スキル(仮想倉庫): "
                            + droppedRarity.display()
                            + ' '
                            + droppedDefinition.name());
        } else if (placement == DropPlacement.FALLBACK_MAIL_OR_INVENTORY
                && droppedRarity != null
                && droppedDefinition != null) {
            parts.add(
                    "スキル(所持品/郵便): "
                            + droppedRarity.display()
                            + ' '
                            + droppedDefinition.name());
        } else if (placement == DropPlacement.FAILED) {
            if (!storeHealthy) {
                parts.add("戦闘データ保護モード中かつ郵便退避に失敗したためスキル報酬を保留しました");
            } else {
                parts.add("仮想倉庫満杯のためスキル付与に失敗（天井維持）");
            }
        }
        return parts;
    }

    static DropPlacement grantDroppedSkill(
            CombatPlayer data,
            SkillItem item,
            int virtualStorageCap,
            Predicate<SkillItem> fallbackDeliver) {
        return grantDroppedSkill(data, item, virtualStorageCap, fallbackDeliver, false);
    }

    static DropPlacement grantDroppedSkill(
            CombatPlayer data,
            SkillItem item,
            int virtualStorageCap,
            Predicate<SkillItem> fallbackDeliver,
            boolean preservePityOnGuaranteed) {
        boolean storageFull = virtualStorageCap > 0 && data.storage().size() >= virtualStorageCap;
        StoredSkill stored = storageFull ? null : data.addSkill(item);
        if (stored != null) {
            if (!preservePityOnGuaranteed) {
                data.pity(0);
            }
            return DropPlacement.VIRTUAL_STORAGE;
        }
        boolean delivered = fallbackDeliver != null && fallbackDeliver.test(item);
        if (delivered) {
            if (!preservePityOnGuaranteed) {
                data.pity(0);
            }
            return DropPlacement.FALLBACK_MAIL_OR_INVENTORY;
        }
        if (!preservePityOnGuaranteed) {
            data.incrementPity();
        }
        return DropPlacement.FAILED;
    }

    private boolean deliverFallback(UUID playerId, UUID mobId, SkillItem item) {
        if (mailbox == null || itemFactory == null || item == null) {
            return false;
        }
        ItemStack stack = itemFactory.create(item);
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        return mailbox.grantSkillItem(playerId, stack, "combat:skill:" + mobId + ":" + playerId);
    }

    private static boolean isRewardedMob(LivingEntity entity) {
        if (entity instanceof ArmorStand
                || entity.getScoreboardTags().contains(TrainingDummyService.TAG_DUMMY)) {
            return false;
        }
        Set<String> tags = entity.getScoreboardTags();
        return tags.contains(CrazyEliteService.TAG_BUFFED)
                || tags.contains("fugu_elite_leader")
                || tags.contains("fugu_hunt_boss");
    }

    private static double maxHealthOf(LivingEntity entity) {
        if (Bukkit.getServer() == null) {
            return 20.0;
        }
        AttributeInstance instance = entity.getAttribute(Attribute.MAX_HEALTH);
        return instance == null ? 20.0 : Math.max(1.0, instance.getValue());
    }

    private static boolean isBossOrLeader(LivingEntity entity) {
        Set<String> tags = entity.getScoreboardTags();
        return tags.contains("fugu_elite_leader") || tags.contains("fugu_hunt_boss");
    }

    private void cleanup() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, Long> entry : lastHitMs.entrySet()) {
            if (now - entry.getValue() <= LEDGER_TTL_MS) {
                continue;
            }
            UUID mobId = entry.getKey();
            lastHitMs.remove(mobId);
            damageByMob.remove(mobId);
        }
        for (Map.Entry<UUID, Long> entry : settledHuntBosses.entrySet()) {
            if (now - entry.getValue() > LEDGER_TTL_MS) {
                settledHuntBosses.remove(entry.getKey(), entry.getValue());
            }
        }
    }

    private static Player resolvePlayer(Entity damager) {
        if (damager instanceof Player player) {
            return player;
        }
        if (damager instanceof Projectile projectile
                && projectile.getShooter() instanceof Player shooter) {
            return shooter;
        }
        return null;
    }
}
