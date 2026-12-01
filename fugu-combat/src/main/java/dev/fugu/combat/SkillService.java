package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.DamageMath;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.HunterTiers;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Executes the P1 Hunter skills. */
public final class SkillService {
    private final JavaPlugin plugin;
    private final CombatConfig config;
    private final PlayerCombatStore store;
    private final SkillItemFactory itemFactory;
    private final CombatStatsService statsService;
    private final CooldownService cooldowns;
    private final SoulService souls;
    private final PassiveService passives;
    private final Map<UUID, Mark> marks = new ConcurrentHashMap<>();
    private final Map<UUID, BackstepState> backstepState = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> ultKills = new ConcurrentHashMap<>();
    private final List<Trap> traps = new CopyOnWriteArrayList<>();
    private static final long RAIN_TICK_INTERVAL_MS = 1_000L;
    private final List<Rain> rains = new CopyOnWriteArrayList<>();
    private final Map<Rain, Long> rainStrikeAt = new ConcurrentHashMap<>();
    private final Map<Rain, Long> rainLastTickAt = new ConcurrentHashMap<>();
    private final ThreadLocal<Boolean> skillDamage = ThreadLocal.withInitial(() -> false);
    private final ThreadLocal<Boolean> skillDamageLanded = ThreadLocal.withInitial(() -> false);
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
        rainLastTickAt.clear();
        marks.clear();
        backstepState.clear();
        ultKills.clear();
        skillDamage.remove();
        skillDamageLanded.remove();
    }

    /** Clears transient per-player state on quit (BUG-082). */
    public void clearPlayer(UUID playerId) {
        if (playerId == null) {
            return;
        }
        backstepState.remove(playerId);
        ultKills.remove(playerId);
    }

    static boolean shouldTickRain(Long lastTickMs, long nowMs, long intervalMs) {
        return lastTickMs == null || nowMs - lastTickMs >= intervalMs;
    }

    public boolean castFromItem(Player player, ItemStack stack) {
        Optional<SkillItem> item = itemFactory.read(stack);
        return item.isPresent() && cast(player, item.get());
    }

    public boolean castFromSlot(Player player, int slot) {
        if (slot < 0 || slot >= 6) {
            player.sendActionBar(Component.text("スロットは 1〜6", NamedTextColor.RED));
            return false;
        }
        CombatPlayer data = store.getOrCreate(player);
        data.ensureLoadout();
        String skillId = data.loadout().get(slot);
        if (skillId == null || skillId.isBlank()) {
            player.sendActionBar(Component.text("そのスロットは空です", NamedTextColor.RED));
            return false;
        }
        Optional<ItemStack> stack = statsService.findItem(player, skillId);
        if (stack.isEmpty()) {
            player.sendActionBar(Component.text("スキルアイテムを持っていません", NamedTextColor.RED));
            return false;
        }
        return itemFactory.read(stack.get()).map(item -> cast(player, item)).orElse(false);
    }

    public boolean cast(Player player, SkillItem item) {
        if (player == null || item == null) {
            return false;
        }
        CombatPlayer data = store.getOrCreate(player);
        if (data.job() != CombatJob.HUNTER) {
            player.sendActionBar(Component.text("ハンターではありません", NamedTextColor.RED));
            return false;
        }
        Optional<SkillDefinition> optional = HunterSkills.byId(item.skillId());
        if (optional.isEmpty()) {
            return false;
        }
        SkillDefinition definition = optional.get();
        if (!definition.jobId().equals("hunter")) {
            player.sendActionBar(Component.text("この職のスキルではありません", NamedTextColor.RED));
            return false;
        }
        if (!hasCrossbow(player)) {
            player.sendActionBar(Component.text("クロスボウを所持してください", NamedTextColor.RED));
            return false;
        }
        long remaining = cooldowns.remainingMillis(player.getUniqueId(), item.skillId());
        if (remaining > 0L) {
            player.sendActionBar(
                    Component.text(
                            definition.name() + " CD " + String.format(java.util.Locale.ROOT, "%.1fs", remaining / 1000.0),
                            NamedTextColor.RED));
            return false;
        }
        int cost = definition.soulCost();
        CombatStats stats = statsService.stats(player);
        int effectiveCost =
                dev.fugu.combat.core.SoulMath.effectiveCost(cost, stats.soulCostPercent());
        if (effectiveCost > 0 && souls.souls(player) < effectiveCost) {
            player.sendActionBar(Component.text("ソウルが足りません", NamedTextColor.RED));
            return false;
        }
        if (!execute(player, definition, item, stats)) {
            return false;
        }
        if (effectiveCost > 0) {
            souls.spend(player, cost);
        }
        cooldowns.mark(
                player.getUniqueId(),
                item.skillId(),
                definition.cooldownMillis(),
                stats::cooldownPercent);
        if (definition.id().equals(HunterSkills.BACKSTEP)) {
            long reduction = HunterTiers.backstepCooldownReductionMillis(item.uniqueTier());
            if (reduction > 0L) {
                cooldowns.reduce(player.getUniqueId(), item.skillId(), reduction);
            }
        }
        if (definition.id().equals(HunterSkills.ULT) && !item.evolved()) {
            Integer kills = ultKills.remove(player.getUniqueId());
            long reduction =
                    HunterTiers.ultCooldownReductionMillis(
                            item.uniqueTier(), kills == null ? 0 : kills);
            if (reduction > 0L) {
                cooldowns.reduce(player.getUniqueId(), item.skillId(), reduction);
            }
        }
        return true;
    }

    private boolean execute(Player player, SkillDefinition definition, SkillItem item, CombatStats stats) {
        return switch (definition.id()) {
            case HunterSkills.RAPID -> rapid(player, item, stats);
            case HunterSkills.TRAP -> trap(player, item);
            case HunterSkills.MARK -> mark(player, item);
            case HunterSkills.BACKSTEP -> backstep(player, item);
            case HunterSkills.RAIN -> rain(player, item);
            case HunterSkills.NET -> net(player, item, stats);
            case HunterSkills.BLAST -> blast(player, item, stats);
            case HunterSkills.ULT -> ult(player, item, stats);
            default -> false;
        };
    }

    private boolean rapid(Player player, SkillItem item, CombatStats stats) {
        LivingEntity target = raycastEntity(player, 24.0);
        Vector direction = player.getEyeLocation().getDirection().normalize();
        Location eye = player.getEyeLocation();
        for (int i = 1; i <= 12; i++) {
            player.getWorld()
                    .spawnParticle(
                            Particle.CRIT,
                            eye.clone().add(direction.clone().multiply(i * 0.8)),
                            1,
                            0,
                            0,
                            0,
                            0);
        }
        player.playSound(player.getLocation(), Sound.ITEM_CROSSBOW_SHOOT, 1.0f, 1.3f);
        if (target == null) {
            return true;
        }
        double base = crossbowBase();
        int shots = item.evolved() ? 5 : 3;
        for (int i = 0; i < shots; i++) {
            int index = i;
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (!target.isValid() || target.isDead()) {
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
                                    applyMark(
                                            target,
                                            10_000L,
                                            item.uniqueTier(),
                                            item.evolved());
                                }
                            },
                            i * 2L);
        }
        return true;
    }

    private boolean trap(Player player, SkillItem item) {
        long active =
                traps.stream().filter(t -> t.owner().equals(player.getUniqueId())).count();
        int limit = item.uniqueTier() >= 1 ? 2 : 1;
        if (active >= limit) {
            player.sendActionBar(Component.text("罠はこれ以上置けません", NamedTextColor.RED));
            return false;
        }
        Location at = player.getLocation().clone();
        traps.add(new Trap(player.getUniqueId(), at, System.currentTimeMillis() + 10_000L, item));
        player.getWorld().spawnParticle(Particle.CRIT, at.clone().add(0, 0.2, 0), 12, 0.4, 0.1, 0.4, 0);
        player.playSound(at, Sound.BLOCK_TRIPWIRE_CLICK_ON, 1.0f, 0.8f);
        player.sendActionBar(Component.text("罠を設置した", NamedTextColor.GREEN));
        return true;
    }

    private boolean mark(Player player, SkillItem item) {
        LivingEntity target = raycastEntity(player, 24.0);
        if (target == null) {
            player.sendActionBar(Component.text("対象がいません", NamedTextColor.RED));
            return false;
        }
        int tier = item.uniqueTier();
        boolean evolved = item.evolved();
        long duration = evolved ? 15_000L : 10_000L;
        applyMark(target, duration, tier, evolved);
        if (evolved) {
            double radius = tier >= 2 ? 8.0 : 5.0;
            for (Entity entity :
                    target.getWorld().getNearbyEntities(target.getLocation(), radius, radius, radius)) {
                if (entity instanceof LivingEntity living
                        && !(entity instanceof Player)
                        && !living.isDead()) {
                    applyMark(living, duration, tier, true);
                }
            }
        } else if (tier >= 2) {
            for (Entity entity : target.getWorld().getNearbyEntities(target.getLocation(), 5, 5, 5)) {
                if (entity instanceof LivingEntity living && !(entity instanceof Player) && !living.isDead()) {
                    applyMark(living, duration, tier, false);
                }
            }
        }
        player.playSound(player.getLocation(), Sound.ENTITY_ARROW_HIT_PLAYER, 1.0f, 1.4f);
        player.sendActionBar(Component.text("狩人の印を付けた", NamedTextColor.GOLD));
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
        player.sendActionBar(Component.text("バックステップ", NamedTextColor.AQUA));
        return true;
    }

    private boolean rain(Player player, SkillItem item) {
        Location center = player.getLocation().clone();
        var targetBlock = player.getTargetBlockExact(20);
        if (targetBlock != null) {
            center = targetBlock.getLocation().add(0.5, 1.0, 0.5);
        }
        double baseRadius = item.evolved() ? 4.5 : 3.0;
        long baseDuration = item.evolved() ? 6_000L : 4_000L;
        rains.add(
                new Rain(
                        player.getUniqueId(),
                        center,
                        System.currentTimeMillis()
                                + HunterTiers.rainDurationMillis(
                                        baseDuration, item.uniqueTier()),
                        HunterTiers.rainRadius(baseRadius, item.uniqueTier()),
                        item));
        player.playSound(center, Sound.ENTITY_ARROW_SHOOT, 1.0f, 0.7f);
        player.sendActionBar(
                Component.text(item.evolved() ? "雷嵐" : "ボルトの雨", NamedTextColor.GREEN));
        return true;
    }

    private boolean net(Player player, SkillItem item, CombatStats stats) {
        boolean hit = netCast(player, item, stats, false);
        if (!hit) {
            player.sendActionBar(Component.text("対象がいません", NamedTextColor.RED));
            return false;
        }
        if (item.uniqueTier() >= 3) {
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (player.isOnline()) {
                                    netCast(player, item, stats, true);
                                }
                            },
                            8L);
        }
        return true;
    }

    private boolean netCast(Player player, SkillItem item, CombatStats stats, boolean secondary) {
        int tier = item.uniqueTier();
        double range = HunterTiers.netRange(tier);
        Vector direction = player.getLocation().getDirection().setY(0).normalize();
        int hits = 0;
        for (Entity entity :
                player.getWorld().getNearbyEntities(player.getLocation(), range, 4.0, range)) {
            if (!(entity instanceof LivingEntity living)
                    || entity instanceof Player
                    || living.isDead()) {
                continue;
            }
            Vector to = living.getLocation().toVector().subtract(player.getLocation().toVector());
            Vector flat = to.clone().setY(0);
            if (flat.lengthSquared() < 0.01 || flat.length() > range) {
                continue;
            }
            if (flat.normalize().dot(direction) < 0.5) {
                continue;
            }
            if (secondary) {
                living.setNoDamageTicks(0);
            }
            damageSkill(player, living, crossbowBase(), 0.4, item, stats);
            applyNetControl(living, tier);
            hits++;
        }
        if (hits > 0) {
            player.getWorld()
                    .spawnParticle(
                            Particle.CRIT,
                            player.getLocation().add(0, 1, 0),
                            16,
                            1.2,
                            0.8,
                            1.2,
                            0.05);
            player.playSound(player.getLocation(), Sound.BLOCK_TRIPWIRE_CLICK_ON, 1.0f, 1.3f);
        }
        return hits > 0;
    }

    private void applyNetControl(LivingEntity victim, int tier) {
        int rootTicks = HunterTiers.netRootTicks(tier);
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
        LivingEntity target = raycastEntity(player, 20.0);
        if (target == null) {
            player.sendActionBar(Component.text("対象がいません", NamedTextColor.RED));
            return false;
        }
        int tier = item.uniqueTier();
        double radius = HunterTiers.blastRadius(tier);
        boolean burn = HunterTiers.blastBurns(tier);
        Location center = target.getLocation().clone();
        damageSkill(player, target, crossbowBase(), 1.6, item, stats);
        if (burn) {
            target.setFireTicks(60);
        }
        blastArea(player, center, item, stats, 0.8, radius, burn, target, false);
        if (HunterTiers.blastDouble(tier)) {
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (!player.isOnline()) {
                                    return;
                                }
                                blastArea(
                                        player, center, item, stats, 0.6, radius, burn, null, true);
                                center.getWorld()
                                        .spawnParticle(
                                                Particle.EXPLOSION, center, 4, 0.5, 0.5, 0.5, 0);
                                center.getWorld()
                                        .playSound(
                                                center,
                                                Sound.ENTITY_GENERIC_EXPLODE,
                                                0.8f,
                                                1.2f);
                            },
                            10L);
        }
        center.getWorld().spawnParticle(Particle.EXPLOSION, center, 6, 0.6, 0.6, 0.6, 0);
        center.getWorld().playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 1.0f, 1.0f);
        return true;
    }

    private void blastArea(
            Player player,
            Location center,
            SkillItem item,
            CombatStats stats,
            double multiplier,
            double radius,
            boolean burn,
            LivingEntity exclude,
            boolean resetInvulnerability) {
        for (Entity entity :
                center.getWorld().getNearbyEntities(center, radius, radius, radius)) {
            if (!(entity instanceof LivingEntity living)
                    || entity instanceof Player
                    || living.isDead()
                    || living.equals(exclude)) {
                continue;
            }
            if (resetInvulnerability) {
                living.setNoDamageTicks(0);
            }
            damageSkill(player, living, crossbowBase(), multiplier, item, stats);
            if (burn) {
                living.setFireTicks(60);
            }
        }
    }

    private boolean ult(Player player, SkillItem item, CombatStats stats) {
        int tier = item.uniqueTier();
        int range = (int) Math.round(HunterTiers.ultRange(20.0, tier));
        Location origin = player.getLocation().clone();
        Vector direction = origin.getDirection().setY(0).normalize();
        if (!item.evolved()) {
            int kills = ultWave(player, item, stats, origin, direction, range, false);
            ultKills.put(player.getUniqueId(), kills);
            player.playSound(origin, Sound.ENTITY_FIREWORK_ROCKET_BLAST, 1.0f, 0.8f);
            player.sendActionBar(Component.text("百獣の斉射！", NamedTextColor.GOLD));
            return true;
        }

        int[] total = {ultWave(player, item, stats, origin, direction, range, false)};
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (player.isOnline()) {
                                total[0] +=
                                        ultWave(
                                                player,
                                                item,
                                                stats,
                                                origin,
                                                direction,
                                                range,
                                                false);
                            }
                        },
                        10L);
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (player.isOnline()) {
                                total[0] +=
                                        ultWave(
                                                player,
                                                item,
                                                stats,
                                                origin,
                                                direction,
                                                range,
                                                tier >= 3);
                            }
                        },
                        20L);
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
                        25L);
        player.playSound(origin, Sound.ENTITY_FIREWORK_ROCKET_BLAST, 1.0f, 0.8f);
        player.sendActionBar(Component.text("百獣の王！", NamedTextColor.GOLD));
        return true;
    }

    private int ultWave(
            Player player,
            SkillItem item,
            CombatStats stats,
            Location origin,
            Vector direction,
            int range,
            boolean allDirections) {
        for (int i = 1; i <= range; i++) {
            player.getWorld()
                    .spawnParticle(
                            Particle.ELECTRIC_SPARK,
                            origin.clone().add(direction.clone().multiply(i)),
                            1,
                            0,
                            0.1,
                            0,
                            0);
        }
        List<Entity> nearby =
                player.getWorld().getNearbyEntities(origin, range, 10, range).stream().toList();
        int kills = 0;
        for (Entity entity : nearby) {
            if (!(entity instanceof LivingEntity living)
                    || entity instanceof Player
                    || living.isDead()) {
                continue;
            }
            Vector to = living.getLocation().toVector().subtract(origin.toVector());
            if (to.lengthSquared() > (double) range * range) {
                continue;
            }
            Vector flat = to.clone().setY(0);
            if (flat.lengthSquared() < 0.01) {
                continue;
            }
            if (!allDirections && flat.normalize().dot(direction) < 0.85) {
                continue;
            }
            damageSkill(player, living, crossbowBase(), 0.8, item, stats);
            if (living.isDead()) {
                kills++;
            }
        }
        return kills;
    }

    private void damageSkill(
            Player player, LivingEntity victim, double base, double multiplier, SkillItem item, CombatStats stats) {
        if (victim == null || victim.isDead()) {
            return;
        }
        double damagePct =
                stats.damagePercent()
                        + stats.skillDamagePercent()
                        + (isElite(victim) ? stats.eliteDamagePercent() : 0)
                        + markBonus(victim)
                        + (passives.has(player, PassiveService.MARK) ? 10.0 : 0.0)
                        + consumeBackstep(player);
        double critChance =
                config.critBasePercent()
                        + stats.critChancePercent()
                        + (passives.has(player, PassiveService.CRIT) ? 5.0 : 0.0);
        boolean crit = DamageMath.rollCrit(critChance, ThreadLocalRandom.current());
        double critDamage = config.critDamageBasePercent() + stats.critDamagePercent();
        double damage =
                DamageMath.skillDamage(
                        base, multiplier * item.powerMultiplier(), damagePct, crit, critDamage);
        damage = DamageMath.clamp(damage, config.skillDamageCap());
        player.getWorld().spawnParticle(Particle.CRIT, victim.getLocation().add(0, 1, 0), 8, 0.2, 0.2, 0.2, 0.1);
        if (crit) {
            player.playSound(victim.getLocation(), Sound.ENTITY_PLAYER_ATTACK_CRIT, 0.8f, 1.3f);
        }
        double finalDamage = damage;
        if (runSkillDamage(() -> victim.damage(finalDamage, player))) {
            souls.add(player, config.soulPerSkillHit());
        }
    }

    public boolean isSkillDamage() {
        return Boolean.TRUE.equals(skillDamage.get());
    }

    public void noteSkillDamageLanded(double finalDamage) {
        if (Boolean.TRUE.equals(skillDamage.get()) && finalDamage > 0.0) {
            skillDamageLanded.set(true);
        }
    }

    private boolean runSkillDamage(Runnable action) {
        skillDamage.set(true);
        skillDamageLanded.set(false);
        try {
            action.run();
            return Boolean.TRUE.equals(skillDamageLanded.get());
        } finally {
            skillDamage.remove();
            skillDamageLanded.remove();
        }
    }

    public double markBonus(LivingEntity victim) {
        if (victim == null) {
            return 0.0;
        }
        Mark mark = marks.get(victim.getUniqueId());
        if (mark == null) {
            return 0.0;
        }
        if (mark.expiry() <= System.currentTimeMillis()) {
            marks.remove(victim.getUniqueId());
            return 0.0;
        }
        return HunterTiers.markBonusPercent(mark.tier()) + (mark.evolved() ? 5.0 : 0.0);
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
        marks.put(
                target.getUniqueId(),
                new Mark(System.currentTimeMillis() + durationMillis, tier, evolved));
        target.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, (int) (durationMillis / 50), 0, false, false, true));
    }

    private static boolean isElite(LivingEntity entity) {
        return entity.getScoreboardTags().contains("fugu_elite") || entity.getScoreboardTags().contains("fugu_elite_leader");
    }

    private LivingEntity raycastEntity(Player player, double range) {
        RayTraceResult result =
                player.getWorld()
                        .rayTraceEntities(
                                player.getEyeLocation(),
                                player.getEyeLocation().getDirection().normalize(),
                                range,
                                0.6,
                                entity ->
                                        entity instanceof LivingEntity
                                                && !(entity instanceof Player)
                                                && !entity.isDead());
        return result == null || !(result.getHitEntity() instanceof LivingEntity living) ? null : living;
    }

    public static double crossbowBase() {
        return 9.0;
    }

    private static boolean hasCrossbow(Player player) {
        if (player.getInventory().getItemInMainHand().getType() == Material.CROSSBOW
                || player.getInventory().getItemInOffHand().getType() == Material.CROSSBOW) {
            return true;
        }
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack != null && stack.getType() == Material.CROSSBOW) {
                return true;
            }
        }
        return false;
    }

    private void tick() {
        long now = System.currentTimeMillis();
        for (Trap trap : traps) {
            if (now >= trap.expiry()) {
                traps.remove(trap);
                continue;
            }
            for (Entity entity : trap.location().getWorld().getNearbyEntities(trap.location(), 1.5, 1.5, 1.5)) {
                if (!(entity instanceof LivingEntity living) || entity instanceof Player || living.isDead()) {
                    continue;
                }
                triggerTrap(trap, living);
                traps.remove(trap);
                break;
            }
        }
        for (Rain rain : rains) {
            if (now >= rain.expiry()) {
                rains.remove(rain);
                rainStrikeAt.remove(rain);
                rainLastTickAt.remove(rain);
                continue;
            }
            // BUG-035: Fire Rain at most once per 1000ms interval instead of twice per even 500ms bucket.
            if (!shouldTickRain(rainLastTickAt.get(rain), now, RAIN_TICK_INTERVAL_MS)) {
                continue;
            }
            rainLastTickAt.put(rain, now);
            Player owner = plugin.getServer().getPlayer(rain.owner());
            if (owner == null || !owner.isOnline()) {
                continue;
            }
            CombatStats stats = statsService.stats(owner);
            boolean evolved = rain.item().evolved();
            int tier = rain.item().uniqueTier();
            LivingEntity strike = null;
            int seen = 0;
            for (Entity entity : rain.center().getWorld().getNearbyEntities(
                    rain.center(), rain.radius(), rain.radius(), rain.radius())) {
                if (!(entity instanceof LivingEntity living) || entity instanceof Player || living.isDead()) {
                    continue;
                }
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
        marks.entrySet().removeIf(entry -> entry.getValue().expiry() <= now);
        backstepState.entrySet().removeIf(entry -> entry.getValue().expiry() <= now);
    }

    private void triggerTrap(Trap trap, LivingEntity victim) {
        Player owner = plugin.getServer().getPlayer(trap.owner());
        if (owner == null || !owner.isOnline()) {
            return;
        }
        CombatStats stats = statsService.stats(owner);
        double damage =
                DamageMath.skillDamage(
                        20.0, trap.item().powerMultiplier(), stats.damagePercent(), false, 0.0);
        boolean landed = runSkillDamage(() -> victim.damage(damage, owner));
        int duration =
                trap.item().evolved()
                        ? 50 + (trap.item().uniqueTier() >= 2 ? 20 : 0)
                        : (trap.item().uniqueTier() >= 2 ? 60 : 40);
        victim.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, duration, 100, false, true, true));
        applyBleed(trap.owner(), victim, trap.item().evolved() ? 4 : 3);
        victim.getWorld().spawnParticle(Particle.EXPLOSION, victim.getLocation(), 3, 0.3, 0.3, 0.3, 0);
        owner.playSound(victim.getLocation(), Sound.BLOCK_TRIPWIRE_ATTACH, 1.0f, 0.7f);
        if (trap.item().uniqueTier() >= 3) {
            for (Entity entity : victim.getWorld().getNearbyEntities(victim.getLocation(), 3, 3, 3)) {
                if (entity instanceof LivingEntity living && !(entity instanceof Player) && !living.isDead()) {
                    living.damage(15.0, owner);
                }
            }
            victim.getWorld().spawnParticle(Particle.EXPLOSION_EMITTER, victim.getLocation(), 1);
        }
        if (landed) {
            souls.add(owner, config.soulPerSkillHit());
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
                                if (victim == null || victim.isDead() || !victim.isValid()) {
                                    return;
                                }
                                Player owner = plugin.getServer().getPlayer(ownerId);
                                if (owner == null || !owner.isOnline()) {
                                    return;
                                }
                                runSkillDamage(() -> victim.damage(1.0, owner));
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

    private record Mark(long expiry, int tier, boolean evolved) {}

    private record BackstepState(long expiry, int charges, double bonusPercent) {}

    private record Trap(UUID owner, Location location, long expiry, SkillItem item) {}

    private record Rain(UUID owner, Location center, long expiry, double radius, SkillItem item) {}
}
