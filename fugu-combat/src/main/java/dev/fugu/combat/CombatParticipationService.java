package dev.fugu.combat;

import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.DropTable;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.ParticipationRules;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatRoll;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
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

/** Tracks per-mob player damage and pays every eligible participant. */
public final class CombatParticipationService implements Listener {
    private static final long LEDGER_TTL_MS = 5L * 60L * 1000L;

    private final JavaPlugin plugin;
    private final CombatConfig config;
    private final PlayerCombatStore store;
    private final SkillItemFactory itemFactory;
    private final MailboxRewards mailbox;
    private final CombatRewards rewards;
    private final Map<UUID, Map<UUID, Double>> damageByMob = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastHitMs = new ConcurrentHashMap<>();
    private BukkitTask cleanupTask;

    public CombatParticipationService(
            JavaPlugin plugin,
            CombatConfig config,
            PlayerCombatStore store,
            SkillItemFactory itemFactory,
            MailboxRewards mailbox,
            CombatRewards rewards) {
        this.plugin = plugin;
        this.config = config;
        this.store = store;
        this.itemFactory = itemFactory;
        this.mailbox = mailbox;
        this.rewards = rewards;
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
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof LivingEntity victim)) {
            return;
        }
        if (!victim.getScoreboardTags().contains(CrazyEliteService.TAG_BUFFED)) {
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

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(EntityDeathEvent event) {
        LivingEntity victim = event.getEntity();
        if (!victim.getScoreboardTags().contains(CrazyEliteService.TAG_BUFFED)) {
            return;
        }
        UUID mobId = victim.getUniqueId();
        Map<UUID, Double> ledger = damageByMob.remove(mobId);
        lastHitMs.remove(mobId);
        if (ledger == null || ledger.isEmpty()) {
            return;
        }
        double maxHealth = Math.max(1.0, victim.getMaxHealth());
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
        for (UUID playerId : eligible) {
            pay(playerId, mobId);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRemove(EntityRemoveEvent event) {
        // BUG-033: Keep participation ledger across chunk unloads so reload + kill still pays.
        if (event.getCause() == EntityRemoveEvent.Cause.UNLOAD) {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity living)) {
            return;
        }
        if (living.getScoreboardTags().contains(CrazyEliteService.TAG_BUFFED)) {
            damageByMob.remove(living.getUniqueId());
            lastHitMs.remove(living.getUniqueId());
        }
    }

    private void pay(UUID playerId, UUID mobId) {
        CombatPlayer data = store.getOrCreate(playerId);
        int coins =
                config.coinMin()
                        + ThreadLocalRandom.current().nextInt(config.coinMax() - config.coinMin() + 1);
        rewards.grantCoins(playerId, coins, "combat:crazy:" + mobId + ":" + playerId + ":coins");

        boolean forced = DropTable.pityReached(data.pity(), config.pity());
        boolean drop =
                forced || ThreadLocalRandom.current().nextDouble() < config.dropChance();
        Rarity droppedRarity = null;
        SkillDefinition droppedDefinition = null;
        if (drop) {
            Rarity rarity = DropTable.rollRarity(DropTable.Source.ELITE, ThreadLocalRandom.current());
            if (forced && rarity == Rarity.COMMON) {
                rarity = Rarity.RARE;
            }
            int min = config.skillLevelMin();
            int max = config.skillLevelMax();
            int level = min + ThreadLocalRandom.current().nextInt(max - min + 1);
            List<SkillDefinition> regular = HunterSkills.regular();
            SkillDefinition definition =
                    regular.get(ThreadLocalRandom.current().nextInt(regular.size()));
            SkillItem item =
                    new SkillItem(
                            definition.id(),
                            level,
                            rarity,
                            rarity.uniqueTier(),
                            StatRoll.roll(rarity, ThreadLocalRandom.current()));
            ItemStack stack = itemFactory.create(item);
            if (stack != null
                    && mailbox.grantSkillItem(
                            playerId,
                            stack,
                            "combat:crazy:" + mobId + ":" + playerId + ":skill")) {
                droppedRarity = rarity;
                droppedDefinition = definition;
                data.pity(0);
            } else {
                data.incrementPity();
            }
        } else {
            data.incrementPity();
        }
        store.save(data);

        Player player = Bukkit.getPlayer(playerId);
        if (player != null && player.isOnline()) {
            StringBuilder message = new StringBuilder("§6[Combat] 参加報酬: コイン ").append(coins);
            if (droppedRarity != null && droppedDefinition != null) {
                message.append(" / スキル: ")
                        .append(droppedRarity.display())
                        .append(' ')
                        .append(droppedDefinition.name());
            }
            player.sendMessage(message.toString());
        }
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
