package dev.fugu.combat;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.api.combat.BossStanceSignals;
import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.CooldownMath;
import dev.fugu.combat.core.RuneEffectAggregator.RuneModifiers;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.util.Vector;

/** Manages Fortnite-style LIFE/COMBAT mode switching, Dodge (with Just Dodge), and Heavy Attack. */
public final class CombatModeService {
    public static final long MODE_SWITCH_IN_COMBAT_CD_MS = 3_000L;
    public static final long IN_COMBAT_WINDOW_MS = 8_000L;
    public static final long DODGE_BASE_CD_MS = 2_000L;
    public static final long DODGE_INVULN_MS = 350L;
    public static final double DEFAULT_DODGE_HORIZONTAL_SPEED = 1.05;
    public static final double DEFAULT_DODGE_VERTICAL_SPEED = 0.22;
    public static final double HUNTER_DODGE_HORIZONTAL_SPEED = 1.62;
    public static final double HUNTER_DODGE_VERTICAL_SPEED = 0.24;
    public static final long HEAVY_BASE_CD_MS = 3_000L;
    public static final long JUST_DODGE_BONUS_MS = 4_000L;
    public static final double JUST_DODGE_BONUS_PERCENT = 25.0;
    public static final int JUST_DODGE_SOULS = 15;
    public static final double JUST_DODGE_BASE_HEAL = 2.0;

    private final PlayerCombatStore store;
    private final CombatStatsService statsService;
    private final SoulService souls;
    private final CombatDamageListener damageListener;
    private final SkillService skillService;
    private CombatCompanionBridge bridge;
    private ComboMacroService macroService;
    private CombatMotionBroadcaster motionBroadcaster;
    private NecroMinionManager minionManager;
    private CombatTreeService treeService;
    private PassiveService passives;

    private final Map<UUID, Long> lastCombatMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> modeSwitchCdUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> dodgeCdUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> dodgeMaxCdMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> dodgeInvulnUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> dodgeJustTriggered = new ConcurrentHashMap<>();
    private final Map<UUID, Long> justDodgeBonusUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, Double> justDodgeBonusPercentMap = new ConcurrentHashMap<>();
    private final Map<UUID, Long> heavyCdUntilMs = new ConcurrentHashMap<>();

    public CombatModeService(
            PlayerCombatStore store,
            CombatStatsService statsService,
            SoulService souls,
            CombatDamageListener damageListener,
            SkillService skillService) {
        this.store = store;
        this.statsService = statsService;
        this.souls = souls;
        this.damageListener = damageListener;
        this.skillService = skillService;
    }

    public void setBridge(CombatCompanionBridge bridge) {
        this.bridge = bridge;
    }

    public void setMacroService(ComboMacroService macroService) {
        this.macroService = macroService;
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

    public void setPassives(PassiveService passives) {
        this.passives = passives;
    }

    public CombatMode mode(Player player) {
        return player == null ? CombatMode.LIFE : store.getOrCreate(player).mode();
    }

    public boolean inCombat(Player player) {
        if (player == null) {
            return false;
        }
        long last = lastCombatMs.getOrDefault(player.getUniqueId(), 0L);
        return System.currentTimeMillis() - last <= IN_COMBAT_WINDOW_MS;
    }

    public void markCombat(Player player) {
        if (player != null) {
            lastCombatMs.put(player.getUniqueId(), System.currentTimeMillis());
        }
    }

    /** Called when a skill is cast via /fuguskill or right-click paper for backward compatibility. */
    public void onSkillCast(Player player) {
        if (player == null) {
            return;
        }
        markCombat(player);
        if (!store.ensureHealthy()) {
            return;
        }
        CombatPlayer data = store.getOrCreate(player);
        if (data.mode() != CombatMode.COMBAT) {
            data.mode(CombatMode.COMBAT);
            store.save(data);
            if (passives != null) {
                passives.apply(player);
            }
            CombatSkillVfxEffects.playModeDrawSound(player, data.job(), true);
            if (bridge != null) {
                bridge.pushImmediate(player, "");
                bridge.pushNearbyPeersImmediate(player);
            }
        }
    }

    public boolean toggleMode(Player player) {
        return setMode(player, mode(player).toggled());
    }

    public boolean setMode(Player player, CombatMode targetMode) {
        if (player == null || targetMode == null) {
            return false;
        }
        if (!store.ensureHealthy()) {
            String err = "現在戦闘データの保護モード中のためモードを変更できません";
            ActionBarOutbox.show("FuguCombat", player, Component.text(err, NamedTextColor.RED));
            player.sendMessage("§c" + err);
            return false;
        }
        CombatPlayer data = store.getOrCreate(player);
        if (data.mode() == targetMode) {
            ActionBarOutbox.show("FuguCombat", player, Component.text(targetMode.display(), NamedTextColor.AQUA));
            return true;
        }
        long now = System.currentTimeMillis();
        UUID id = player.getUniqueId();
        boolean activeCombat = inCombat(player);
        if (activeCombat) {
            long until = modeSwitchCdUntilMs.getOrDefault(id, 0L);
            if (now < until) {
                long remain = until - now;
                ActionBarOutbox.show("FuguCombat", player,
                        Component.text(
                                String.format(Locale.ROOT, "戦闘中の切替CD あと %.1fs", remain / 1000.0),
                                NamedTextColor.RED));
                return false;
            }
            modeSwitchCdUntilMs.put(id, now + MODE_SWITCH_IN_COMBAT_CD_MS);
        }
        data.mode(targetMode);
        store.save(data);
        if (passives != null) {
            passives.apply(player);
        }
        if (targetMode == CombatMode.LIFE) {
            if (macroService != null) {
                macroService.stop(id);
            }
            if (minionManager != null) {
                minionManager.despawnAll(id);
            }
            if (motionBroadcaster != null) {
                motionBroadcaster.broadcastStop(player);
            }
        }
        CombatSkillVfxEffects.playModeDrawSound(player, data.job(), targetMode == CombatMode.COMBAT);
        String msg = targetMode.display();
        ActionBarOutbox.show("FuguCombat", player,
                Component.text(
                        msg,
                        targetMode == CombatMode.COMBAT ? NamedTextColor.GOLD : NamedTextColor.GREEN));
        if (bridge != null) {
            bridge.pushImmediate(player, msg);
            bridge.pushNearbyPeersImmediate(player);
        }
        try {
            AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH1_COMBAT_MODE);
        } catch (Throwable ignored) {
            // guide is optional; never affect the primary action
        }
        return true;
    }

    public boolean dodge(Player player) {
        if (player == null) {
            return false;
        }
        CombatPlayer data = store.getOrCreate(player);
        if (data.job() == null || !data.job().implemented()) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("戦闘ジョブ未選択。/combat class で選択してください", NamedTextColor.RED));
            return false;
        }
        if (data.mode() != CombatMode.COMBAT) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("戦闘モード（G）に切り替えてください", NamedTextColor.RED));
            return false;
        }
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        long until = dodgeCdUntilMs.getOrDefault(id, 0L);
        if (now < until) {
            ActionBarOutbox.show("FuguCombat", player,
                    Component.text(
                            String.format(Locale.ROOT, "回避 CD %.1fs", (until - now) / 1000.0),
                            NamedTextColor.RED));
            return false;
        }
        CombatStats stats = statsService.stats(player);
        RuneModifiers mods = treeService == null ? null : treeService.activeModifiers(player);
        long effectiveCd = effectiveDodgeCdMs(data, stats, mods);
        long invulnMs =
                DODGE_INVULN_MS
                        + (data.hasPassive(PassiveService.SHADOW_STEP) ? 80L : 0L)
                        + (mods == null ? 0L : mods.dodgeInvulnBonusMs());
        dodgeCdUntilMs.put(id, now + effectiveCd);
        dodgeMaxCdMs.put(id, effectiveCd);
        dodgeInvulnUntilMs.put(id, now + invulnMs);
        dodgeJustTriggered.put(id, false);
        markCombat(player);

        Vector move = player.getVelocity().clone().setY(0);
        if (move.lengthSquared() < 0.01) {
            move = player.getLocation().getDirection().setY(0);
        }
        if (move.lengthSquared() < 1.0e-6) {
            move = new Vector(0, 0, 1);
        } else {
            move.normalize();
        }
        Vector moveDir = move.clone();
        player.setVelocity(
                move.multiply(dodgeHorizontalSpeed(data.job()))
                        .setY(dodgeVerticalSpeed(data.job())));
        player.getWorld().spawnParticle(Particle.CLOUD, player.getLocation(), 10, 0.25, 0.1, 0.25, 0.03);
        if (data.job() == CombatJob.HUNTER) {
            CombatSkillVfxEffects.playHunterDodgeWake(
                    skillService == null ? null : skillService.plugin(), player, moveDir);
        }
        player.playSound(player.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 0.5f, 1.5f);
        if (data.hasPassive(PassiveService.KS_PHANTOM)) {
            skillService.grantPhantomCharge(player, 5_000L);
            skillService.triggerPhantomFollowUp(player);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text("回避！", NamedTextColor.AQUA));
        if (motionBroadcaster != null) {
            motionBroadcaster.broadcastPlay(
                    player, CombatMotionBroadcaster.motionIdForDodge(data.job(), false), 1.0f, 0);
        }
        if (bridge != null) {
            bridge.pushImmediate(player, "回避");
        }
        return true;
    }

    public boolean tryHandleDodgeInvulnerability(Player player, EntityDamageEvent event) {
        if (player == null || event == null) {
            return false;
        }
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        long invulnUntil = dodgeInvulnUntilMs.getOrDefault(id, 0L);
        if (now > invulnUntil) {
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
        boolean enemyAttack =
                event instanceof EntityDamageByEntityEvent
                        || cause == EntityDamageEvent.DamageCause.PROJECTILE
                        || cause == EntityDamageEvent.DamageCause.ENTITY_ATTACK
                        || cause == EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK
                        || cause == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION
                        || cause == EntityDamageEvent.DamageCause.MAGIC
                        || cause == EntityDamageEvent.DamageCause.SONIC_BOOM;
        if (enemyAttack && !Boolean.TRUE.equals(dodgeJustTriggered.get(id))) {
            dodgeJustTriggered.put(id, true);
            // B-275 §3.3-8: ジャスト回避成立を体勢蓄積側（レイド）へ通知する（ハントは既存経路のみ利用）。
            BossStanceSignals.emitJustDodge(id, CombatBossElement.resolveDamageSource(event));
            if (skillService != null && skillService.plugin() != null) {
                player.setMetadata("fugu_just_dodge_at_ms", new org.bukkit.metadata.FixedMetadataValue(skillService.plugin(), now));
            }
            souls.add(player, JUST_DODGE_SOULS);
            damageListener.keepComboAlive(id);
            CombatPlayer data = store.getOrCreate(player);
            RuneModifiers mods = treeService == null ? null : treeService.activeModifiers(player);
            double counterBonus =
                    JUST_DODGE_BONUS_PERCENT
                            + (data.hasPassive(PassiveService.SHADOW_STEP) ? 35.0 : 0.0)
                            + (mods == null ? 0.0 : mods.justDodgeCounterPct());
            justDodgeBonusUntilMs.put(id, now + JUST_DODGE_BONUS_MS);
            justDodgeBonusPercentMap.put(id, counterBonus);
            CombatStats stats = statsService.stats(player);
            int healPct = stats.healingPercent() + (mods == null ? 0 : mods.healingPct());
            double heal = JUST_DODGE_BASE_HEAL * Math.max(0.20, 1.0 + Math.min(300, healPct) / 100.0);
            if (heal > 0.0 && !player.isDead() && player.getHealth() > 0.0) {
                player.setHealth(Math.min(maxHealthOf(player), player.getHealth() + heal));
            }
            player.getWorld()
                    .spawnParticle(Particle.END_ROD, player.getLocation().add(0, 1, 0), 16, 0.35, 0.4, 0.35, 0.05);
            player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.8f);
            player.playSound(player.getLocation(), Sound.ITEM_TRIDENT_RETURN, 0.7f, 1.5f);
            CombatSkillVfxEffects.playJustDodgeAudio(player);
            String msg = "ジャスト回避！ ソウル+15 / 次攻撃+" + Math.round(counterBonus) + "%";
            ActionBarOutbox.show("FuguCombat", player, Component.text(msg, NamedTextColor.GOLD));
            if (motionBroadcaster != null) {
                motionBroadcaster.broadcastPlay(
                        player, CombatMotionBroadcaster.motionIdForDodge(data.job(), true), 1.0f, 3);
            }
            if (bridge != null) {
                bridge.pushImmediate(player, msg);
            }
        }
        return true;
    }

    public double consumeJustDodgeBonus(Player player) {
        if (player == null) {
            return 0.0;
        }
        UUID id = player.getUniqueId();
        Long until = justDodgeBonusUntilMs.remove(id);
        Double bonus = justDodgeBonusPercentMap.remove(id);
        if (until == null || System.currentTimeMillis() > until) {
            return 0.0;
        }
        return bonus == null ? JUST_DODGE_BONUS_PERCENT : bonus;
    }

    public boolean heavyAttack(Player player) {
        if (player == null) {
            return false;
        }
        CombatPlayer data = store.getOrCreate(player);
        if (data.job() == null || !data.job().implemented()) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("戦闘ジョブ未選択。/combat class で選択してください", NamedTextColor.RED));
            return false;
        }
        if (data.mode() != CombatMode.COMBAT) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("戦闘モード（G）に切り替えてください", NamedTextColor.RED));
            return false;
        }
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        long until = heavyCdUntilMs.getOrDefault(id, 0L);
        if (now < until) {
            ActionBarOutbox.show("FuguCombat", player,
                    Component.text(
                            String.format(Locale.ROOT, "重撃 CD %.1fs", (until - now) / 1000.0),
                            NamedTextColor.RED));
            return false;
        }
        CombatStats stats = statsService.stats(player);
        RuneModifiers mods = treeService == null ? null : treeService.activeModifiers(player);
        int castSpeed = effectiveCastSpeed(data, stats, mods);
        long effectiveCd = CooldownMath.scaleByCastSpeedMillis(HEAVY_BASE_CD_MS, castSpeed);
        heavyCdUntilMs.put(id, now + effectiveCd);
        markCombat(player);

        boolean comboEnhanced =
                damageListener.comboIndex(id) >= 1 && damageListener.comboRemainMillis(id) > 0L;
        boolean heavyMaster = data.hasPassive(PassiveService.HEAVY_MASTER);
        double bonusDmgPct = (heavyMaster ? 22.0 : 0.0) + (mods == null ? 0.0 : mods.heavyDamagePct());
        SkillService.HeavyAttackOutcome outcome =
                skillService.executeHeavyAttackWithOutcome(player, comboEnhanced, bonusDmgPct);
        if (outcome.realHits() > 0) {
            int heavySouls =
                    (comboEnhanced ? 12 : 8)
                            + (heavyMaster ? 6 : 0)
                            + (mods == null ? 0 : mods.soulOnHitBonus());
            souls.add(player, heavySouls);
        }
        damageListener.keepComboAlive(id);
        if (motionBroadcaster != null) {
            String motionId = CombatMotionBroadcaster.motionIdForHeavy(data.job(), comboEnhanced);
            float speed = CombatMotionBroadcaster.speedForCastSpeed(castSpeed);
            int hitstopFrames =
                    CombatMotionBroadcaster.hitstopFramesForHeavy(
                            comboEnhanced, outcome.hitAny(), false);
            motionBroadcaster.broadcastPlay(player, motionId, speed, hitstopFrames);
        }
        if (bridge != null) {
            bridge.pushImmediate(player, comboEnhanced ? "連携重撃！" : "重撃！");
        }
        return true;
    }

    public long dodgeCdMs(UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        return Math.max(0L, dodgeCdUntilMs.getOrDefault(playerId, 0L) - System.currentTimeMillis());
    }

    public long dodgeMaxMs(UUID playerId, CombatStats stats) {
        if (playerId != null && dodgeMaxCdMs.containsKey(playerId)) {
            return dodgeMaxCdMs.get(playerId);
        }
        CombatPlayer data = playerId == null ? null : store.get(playerId);
        RuneModifiers mods = (playerId == null || treeService == null) ? null : treeService.activeModifiers(playerId);
        return effectiveDodgeCdMs(data, stats, mods);
    }

    public long justDodgeRemainMs(UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        return Math.max(0L, justDodgeBonusUntilMs.getOrDefault(playerId, 0L) - System.currentTimeMillis());
    }

    public void clear(UUID playerId) {
        if (playerId == null) {
            return;
        }
        lastCombatMs.remove(playerId);
        modeSwitchCdUntilMs.remove(playerId);
        dodgeCdUntilMs.remove(playerId);
        dodgeMaxCdMs.remove(playerId);
        dodgeInvulnUntilMs.remove(playerId);
        dodgeJustTriggered.remove(playerId);
        justDodgeBonusUntilMs.remove(playerId);
        justDodgeBonusPercentMap.remove(playerId);
        heavyCdUntilMs.remove(playerId);
        if (skillService != null && skillService.plugin() != null) {
            Player online = org.bukkit.Bukkit.getPlayer(playerId);
            if (online != null) {
                online.removeMetadata("fugu_just_dodge_at_ms", skillService.plugin());
            }
        }
    }

    public static double dodgeHorizontalSpeed(CombatJob job) {
        return job == CombatJob.HUNTER
                ? HUNTER_DODGE_HORIZONTAL_SPEED
                : DEFAULT_DODGE_HORIZONTAL_SPEED;
    }

    public static double dodgeVerticalSpeed(CombatJob job) {
        return job == CombatJob.HUNTER
                ? HUNTER_DODGE_VERTICAL_SPEED
                : DEFAULT_DODGE_VERTICAL_SPEED;
    }

    private static int effectiveCastSpeed(CombatPlayer data, CombatStats stats, RuneModifiers mods) {
        int base = stats == null ? 0 : stats.castSpeedPercent();
        int bonus = (data != null && data.hasPassive(PassiveService.QUICK)) ? 8 : 0;
        int runeBonus = mods == null ? 0 : mods.castSpeedPct();
        return Math.min(50, Math.max(0, base + bonus + runeBonus));
    }

    private static long effectiveDodgeCdMs(CombatPlayer data, CombatStats stats, RuneModifiers mods) {
        long cd =
                CooldownMath.scaleByCastSpeedMillis(
                        DODGE_BASE_CD_MS, effectiveCastSpeed(data, stats, mods));
        if (data != null && data.hasPassive(PassiveService.AGILITY)) {
            cd = Math.max(1L, Math.round(cd * 0.88));
        }
        if (mods != null && mods.dodgeCdPct() != 0) {
            double scale = Math.max(0.30, 1.0 + mods.dodgeCdPct() / 100.0);
            cd = Math.max(250L, Math.round(cd * scale));
        }
        return cd;
    }

    private static double maxHealthOf(Player player) {
        AttributeInstance instance = player.getAttribute(Attribute.MAX_HEALTH);
        return instance == null ? 20.0 : Math.max(1.0, instance.getValue());
    }
}
