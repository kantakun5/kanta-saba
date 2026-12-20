package dev.fugu.combat;

import dev.fugu.api.combat.BossStanceRegistry;
import dev.fugu.api.combat.BossStanceView;
import dev.fugu.combat.core.CombatProtocolCodec;
import dev.fugu.combat.prep.BossPrepTarget;
import dev.fugu.combat.core.CombatProtocolCodec.TargetSnapshot;
import dev.fugu.combat.core.ElementType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Boss;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * Tracks each player's most recently hit living target (6s TTL) and builds live {@link
 * TargetSnapshot} payloads for the Companion HUD target bar.
 */
public final class CombatTargetTracker implements Listener {
    public static final long TARGET_TTL_MS = 6_000L;
    public static final int STUN_SLOWNESS_AMPLIFIER_THRESHOLD = 4;

    private static final PlainTextComponentSerializer PLAIN_TEXT =
            PlainTextComponentSerializer.plainText();

    private record TrackedTarget(UUID targetId, long lastHitMs) {}

    private final Map<UUID, TrackedTarget> targets = new ConcurrentHashMap<>();
    private final LongSupplier clock;
    private SkillService skillService;
    private ElementalReactionService elementalReactions;

    public CombatTargetTracker() {
        this(System::currentTimeMillis);
    }

    CombatTargetTracker(LongSupplier clock) {
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }

    public void setSkillService(SkillService skillService) {
        this.skillService = skillService;
    }

    public void setElementalReactions(ElementalReactionService elementalReactions) {
        this.elementalReactions = elementalReactions;
    }

    public void recordHit(Player attacker, LivingEntity victim) {
        if (attacker == null || victim == null || victim instanceof Player) {
            return;
        }
        Set<String> tags = victim.getScoreboardTags();
        if (tags != null
                && (tags.contains(NecroMinionManager.TAG_MINION)
                        || PetTargetGuard.isProtectedPet(victim))) {
            return;
        }
        if (victim instanceof ArmorStand
                && (tags == null || !tags.contains(TrainingDummyService.TAG_DUMMY))) {
            return;
        }
        targets.put(attacker.getUniqueId(), new TrackedTarget(victim.getUniqueId(), clock.getAsLong()));
    }

    public void clear(UUID playerId) {
        if (playerId != null) {
            targets.remove(playerId);
        }
    }

    public void clearAll() {
        targets.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        if (event != null && event.getPlayer() != null) {
            clear(event.getPlayer().getUniqueId());
        }
    }

    public TargetSnapshot resolveSnapshot(Player player) {
        if (player == null || !player.isOnline()) {
            return TargetSnapshot.inactive();
        }
        UUID playerId = player.getUniqueId();
        TrackedTarget tracked = targets.get(playerId);
        if (tracked == null) {
            return TargetSnapshot.inactive();
        }
        long now = clock.getAsLong();
        if (now - tracked.lastHitMs() > TARGET_TTL_MS) {
            targets.remove(playerId, tracked);
            return TargetSnapshot.inactive();
        }
        Entity entity = resolveEntity(player, tracked.targetId());
        if (!(entity instanceof LivingEntity target) || target.isDead() || !target.isValid()) {
            targets.remove(playerId, tracked);
            return TargetSnapshot.inactive();
        }
        World playerWorld = player.getWorld();
        World targetWorld = target.getWorld();
        Location playerLoc = player.getLocation();
        Location targetLoc = target.getLocation();
        if (playerWorld == null
                || targetWorld == null
                || !playerWorld.equals(targetWorld)
                || playerLoc == null
                || targetLoc == null) {
            targets.remove(playerId, tracked);
            return TargetSnapshot.inactive();
        }
        double dist = playerLoc.distance(targetLoc);
        if (!Double.isFinite(dist)) {
            dist = 0.0;
        }
        String name = resolveTargetName(target);
        double hp = Math.max(0.0, target.getHealth()) + Math.max(0.0, target.getAbsorptionAmount());
        double maxHp = resolveMaxHealth(target, hp);
        boolean boss = isBossTarget(target);
        List<String> debuffs = collectDebuffs(target, elementalReactions, skillService);
        // B-275 §3.3-9: ボスの体勢ビューがあれば任意フィールドを付与する（非ボス・未登録は従来どおり省略）。
        // 残り時間は単調ナノ秒で算出する（上の clock はミリ秒壁時計のため混同しない）。
        if (boss) {
            Optional<BossStanceView> view = BossStanceRegistry.find(target.getUniqueId());
            if (view.isPresent()) {
                CombatTargetStance.Fields stance =
                        CombatTargetStance.from(view.get(), System.nanoTime());
                if (stance != null) {
                    return new TargetSnapshot(
                            true,
                            name,
                            hp,
                            maxHp,
                            dist,
                            boss,
                            debuffs,
                            stance.weakness(),
                            stance.stance(),
                            stance.stanceMax(),
                            stance.stanceBroken(),
                            stance.staggerRemainMs(),
                            stance.stanceLockedMs());
                }
            }
        }
        return new TargetSnapshot(true, name, hp, maxHp, dist, boss, debuffs);
    }

    private static double resolveMaxHealth(LivingEntity target, double fallbackHp) {
        if (target == null || Bukkit.getServer() == null) {
            return Math.max(1.0, fallbackHp);
        }
        try {
            AttributeInstance maxAttr = target.getAttribute(Attribute.MAX_HEALTH);
            return maxAttr == null ? Math.max(1.0, fallbackHp) : Math.max(1.0, maxAttr.getValue());
        } catch (RuntimeException | LinkageError ignored) {
            return Math.max(1.0, fallbackHp);
        }
    }

    private static Entity resolveEntity(Player player, UUID entityId) {
        Server server = player.getServer();
        if (server != null) {
            Entity found = server.getEntity(entityId);
            if (found != null) {
                return found;
            }
        }
        World world = player.getWorld();
        return world != null ? world.getEntity(entityId) : null;
    }

    @SuppressWarnings("deprecation")
    static String resolveTargetName(LivingEntity target) {
        if (target == null) {
            return "";
        }
        Component custom = target.customName();
        if (custom != null) {
            String plain = PLAIN_TEXT.serialize(custom);
            if (plain != null && !plain.isBlank()) {
                return plain;
            }
        }
        String legacy = target.getCustomName();
        if (legacy != null && !legacy.isBlank()) {
            return legacy;
        }
        String name = target.getName();
        if (name != null && !name.isBlank()) {
            return name;
        }
        EntityType type = target.getType();
        return type == null ? "Target" : type.name();
    }

    static boolean isBossTarget(LivingEntity target) {
        if (target == null) {
            return false;
        }
        if (target instanceof Boss) {
            return true;
        }
        EntityType type = target.getType();
        if (type == EntityType.WITHER
                || type == EntityType.ENDER_DRAGON
                || type == EntityType.WARDEN
                || type == EntityType.ELDER_GUARDIAN) {
            return true;
        }
        Set<String> tags = target.getScoreboardTags();
        if (tags == null || tags.isEmpty()) {
            return false;
        }
        return tags.contains("fugu_hunt_boss")
                || tags.contains(BossPrepTarget.RAID_BOSS_TAG)
                || tags.contains("boss")
                || tags.contains("fugu_elite_leader")
                || tags.contains("fugu_combat_crazy_elite")
                || tags.contains("fugu_elite")
                || tags.contains("fugu_dummy_boss");
    }

    public static List<String> collectDebuffs(
            LivingEntity target,
            ElementalReactionService reactions,
            SkillService skills) {
        if (target == null) {
            return List.of();
        }
        boolean onFire = target.getFireTicks() > 0;
        boolean frozen = target.getFreezeTicks() > 0;
        Collection<PotionEffect> effects = target.getActivePotionEffects();
        ElementType aura = reactions == null ? null : reactions.activeAura(target);
        boolean catalyzed =
                reactions != null && reactions.catalyzeVulnerabilityPercent(target) > 0.0;
        boolean marked = skills != null && skills.markBonus(target) > 0.0;
        boolean cursed = skills != null && skills.hasCurse(target);
        boolean vulnerable = skills != null && skills.vulnerabilityBonus(target) > 0.0;
        return collectDebuffs(
                onFire, frozen, effects, aura, catalyzed, marked, cursed, vulnerable);
    }

    /** Pure debuff key representation decoupled from Paper registry initialization. */
    public record DebuffEffectKey(String key, int amplifier) {}

    public static List<String> collectDebuffs(
            boolean onFire,
            boolean frozen,
            Collection<PotionEffect> effects,
            ElementType activeAura,
            boolean catalyzed,
            boolean marked,
            boolean cursed,
            boolean vulnerable) {
        List<DebuffEffectKey> keys;
        if (effects == null || effects.isEmpty()) {
            keys = List.of();
        } else {
            keys = new ArrayList<>(effects.size());
            for (PotionEffect effect : effects) {
                if (effect == null || effect.getType() == null) {
                    continue;
                }
                PotionEffectType type = effect.getType();
                String key =
                        type.getKey() != null
                                ? type.getKey().getKey()
                                : type.toString();
                keys.add(new DebuffEffectKey(key, effect.getAmplifier()));
            }
        }
        return collectDebuffsFromKeys(
                onFire, frozen, keys, activeAura, catalyzed, marked, cursed, vulnerable);
    }

    public static List<String> collectDebuffsFromKeys(
            boolean onFire,
            boolean frozen,
            Collection<DebuffEffectKey> effectKeys,
            ElementType activeAura,
            boolean catalyzed,
            boolean marked,
            boolean cursed,
            boolean vulnerable) {
        Set<String> codes = new LinkedHashSet<>();
        if (onFire) {
            codes.add("BURN");
        }
        if (frozen) {
            codes.add("FROST");
        }
        if (effectKeys != null) {
            for (DebuffEffectKey effect : effectKeys) {
                if (effect == null || effect.key() == null) {
                    continue;
                }
                String key = effect.key().trim().toLowerCase(Locale.ROOT);
                if ("poison".equals(key) || "wither".equals(key)) {
                    codes.add("POISON");
                } else if ("slowness".equals(key) || "slow".equals(key)) {
                    if (effect.amplifier() >= STUN_SLOWNESS_AMPLIFIER_THRESHOLD) {
                        codes.add("STUN");
                    } else {
                        codes.add("SLOW");
                    }
                } else if ("weakness".equals(key)) {
                    codes.add("WEAK");
                }
            }
        }
        if (activeAura != null) {
            switch (activeAura) {
                case FIRE -> codes.add("BURN");
                case ICE -> codes.add("FROST");
                case LIGHTNING -> codes.add("SHOCK");
                case NATURE -> codes.add("POISON");
                case DARK -> codes.add("CURSE");
                case LIGHT -> {} // Light aura has no negative debuff chip.
            }
        }
        if (catalyzed) {
            codes.add("SHOCK");
        }
        if (marked) {
            codes.add("MARK");
        }
        if (cursed) {
            codes.add("CURSE");
        }
        if (vulnerable) {
            codes.add("WEAK");
        }
        if (codes.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(Math.min(codes.size(), CombatProtocolCodec.MAX_TARGET_DEBUFFS));
        for (String code : codes) {
            out.add(code);
            if (out.size() >= CombatProtocolCodec.MAX_TARGET_DEBUFFS) {
                break;
            }
        }
        return List.copyOf(out);
    }
}
