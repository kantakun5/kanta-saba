package dev.fugu.rpg.hunt;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.api.combat.BossElement;
import dev.fugu.api.combat.BossStanceRegistry;
import dev.fugu.api.combat.BossStanceTracker;
import dev.fugu.api.combat.BossStanceTuning;
import dev.fugu.rpg.jobskill.JobSkillType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/**
 * nikillum four arts gated by HP phase. One string at a time
 * (combo occupies the lock for the whole chain). Adds are outside the four.
 */
public final class HuntBossKit {
    public static final String HARDEN_TAG = "fugu_hunt_harden";
    static final long MOLTEN_JUDGMENT_FISSURE_ERUPT_TICK = 76L;
    static final long MOLTEN_JUDGMENT_STAGGER_TICK = 78L;

    private static final int WARN_RANGE = 48;
    private static final double SPIN_RADIUS = 10.0;

    private final JavaPlugin plugin;
    private final HuntSpawner spawner;
    private final Predicate<String> encounterLive;
    private final String encounterId;
    private final UUID bossId;
    private final List<UUID> addIds;
    private final HuntTelegraph telegraph;

    private final HuntKitKind kind;
    private final Supplier<java.util.Optional<Location>> arenaSupplier;
    private final double arenaRadius;
    private final double arenaHeight;
    private final HuntVirtualHealthPool virtualHealth;
    private final AshvaldCompanionBridge companionBridge;
    private final Supplier<Collection<UUID>> participantsSupplier;
    private HuntPhase phase = HuntPhase.ONE;
    private boolean busy;
    private volatile boolean closed;
    private int moveGen;
    private long recoverUntilMs;
    private long nextSummonMs;
    private boolean enraged;
    private UUID baitId;
    private long baitUntilMs;
    private final Map<UUID, Long> braceUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> clutch = new ConcurrentHashMap<>();
    private final List<HealZone> healZones = new ArrayList<>();
    private String casting = "";

    // B-275 Lane B1: 共通体勢（非 Ashvald）＋固有深化フィールド
    private final HuntBossStanceBridge stanceBridge;
    private final HuntChogathSpikeField spikeField = new HuntChogathSpikeField();
    private final HuntIgnisLavaField lavaField = new HuntIgnisLavaField();
    private final HuntGlaciesPrisonField prisonField = new HuntGlaciesPrisonField();
    private final Map<Long, HuntGroundAoE.Zone> spikeZones = new ConcurrentHashMap<>();
    private final Map<Long, HuntGroundAoE.Zone> lavaZones = new ConcurrentHashMap<>();
    private final Map<Long, Location> spikeLocations = new ConcurrentHashMap<>();
    private final Map<Long, Location> lavaLocations = new ConcurrentHashMap<>();
    private org.bukkit.scheduler.BukkitTask spikeFieldTask;
    private org.bukkit.scheduler.BukkitTask lavaFieldTask;
    private long ashvaldStaggerStartedWallMs;

    // Ashvald two-phase & Companion 144fps state
    private static final String DEFAULT_ASHVALD_SUBTITLE_P1 = "第一形態・黒鉄の覇王";
    private static final String DEFAULT_ASHVALD_SUBTITLE_P2 = "第二形態・溶鉄の覇王";
    private int ashvaldPhase = 1;
    private boolean ashvaldPhase2Triggered;
    private volatile boolean ashvaldInvulnerable;
    private byte ashvaldMotionId = AshvaldCompanionBridge.MOTION_IDLE;
    private long ashvaldMotionStartedMs;
    private int ashvaldMotionDurationMs;
    private double ashvaldTargetX;
    private double ashvaldTargetY;
    private double ashvaldTargetZ;
    private float ashvaldCameraShake;
    private int ashvaldFlags;
    private String ashvaldSubtitle = DEFAULT_ASHVALD_SUBTITLE_P1;
    private final AshvaldStanceTracker ashvaldStanceTracker = new AshvaldStanceTracker();

    public HuntBossKit(
            JavaPlugin plugin,
            HuntSpawner spawner,
            String encounterId,
            UUID bossId,
            List<UUID> addIds,
            Predicate<String> encounterLive) {
        this(plugin, spawner, encounterId, bossId, addIds, encounterLive, HuntKitKind.NIKILLUM);
    }

    public HuntBossKit(
            JavaPlugin plugin,
            HuntSpawner spawner,
            String encounterId,
            UUID bossId,
            List<UUID> addIds,
            Predicate<String> encounterLive,
            HuntKitKind kind) {
        this(
                plugin,
                spawner,
                encounterId,
                bossId,
                addIds,
                encounterLive,
                kind,
                java.util.Optional::empty,
                HuntArena.DEFAULT_RADIUS,
                HuntArena.DEFAULT_HEIGHT);
    }

    public HuntBossKit(
            JavaPlugin plugin,
            HuntSpawner spawner,
            String encounterId,
            UUID bossId,
            List<UUID> addIds,
            Predicate<String> encounterLive,
            HuntKitKind kind,
            Supplier<java.util.Optional<Location>> arenaSupplier,
            double arenaRadius,
            double arenaHeight) {
        this(
                plugin,
                spawner,
                encounterId,
                bossId,
                addIds,
                encounterLive,
                kind,
                arenaSupplier,
                arenaRadius,
                arenaHeight,
                null,
                null,
                List::of);
    }

    public HuntBossKit(
            JavaPlugin plugin,
            HuntSpawner spawner,
            String encounterId,
            UUID bossId,
            List<UUID> addIds,
            Predicate<String> encounterLive,
            HuntKitKind kind,
            Supplier<java.util.Optional<Location>> arenaSupplier,
            double arenaRadius,
            double arenaHeight,
            HuntVirtualHealthPool virtualHealth,
            AshvaldCompanionBridge companionBridge,
            Supplier<Collection<UUID>> participantsSupplier) {
        this.plugin = plugin;
        this.spawner = spawner;
        this.encounterId = encounterId;
        this.bossId = bossId;
        this.addIds = addIds;
        this.encounterLive = encounterLive;
        this.kind = kind == null ? HuntKitKind.NIKILLUM : kind;
        this.arenaSupplier = arenaSupplier == null ? java.util.Optional::empty : arenaSupplier;
        this.arenaRadius = arenaRadius > 4.0d ? arenaRadius : HuntArena.DEFAULT_RADIUS;
        this.arenaHeight = arenaHeight > 4.0d ? arenaHeight : HuntArena.DEFAULT_HEIGHT;
        this.virtualHealth = virtualHealth;
        this.companionBridge = companionBridge;
        this.participantsSupplier = participantsSupplier == null ? List::of : participantsSupplier;
        this.stanceBridge =
                new HuntBossStanceBridge(
                        this.kind.id(), this.kind.weaknessElement(), BossStanceTuning.defaults());
        this.telegraph = new HuntTelegraph(plugin, encounterId, encounterLive,
                this.kind == HuntKitKind.ASHVALD && companionBridge != null
                        ? rings -> companionBridge.broadcastZones(bossId, rings) : null);
        long now = System.currentTimeMillis();
        this.nextSummonMs = now + 10_000L;
        this.recoverUntilMs = now + 4_000L;
        this.ashvaldMotionStartedMs = now;
    }

    public HuntPhase phase() {
        return phase;
    }

    public HuntKitKind kind() {
        return kind;
    }

    public void shutdown() {
        closed = true;
        moveGen++;
        BossStanceRegistry.remove(bossId);
        stopSpikeFieldTask();
        stopLavaFieldTask();
        closeAllZones(spikeZones);
        closeAllZones(lavaZones);
        spikeZones.clear();
        lavaZones.clear();
        spikeLocations.clear();
        lavaLocations.clear();
        spikeField.clear();
        lavaField.clear();
        prisonField.clear();
        stanceBridge.endBeam();
        stanceBridge.endCharged();
        telegraph.cancelAll();
        busy = false;
        LivingEntity boss = bossOrNull();
        if (boss != null) {
            boss.removeScoreboardTag(HARDEN_TAG);
        }
    }

    private static void closeAllZones(Map<Long, HuntGroundAoE.Zone> zones) {
        for (HuntGroundAoE.Zone zone : zones.values()) {
            if (zone != null) {
                zone.close();
            }
        }
    }

    /** HuntService が config から作成したチューニングを適用する（蓄積開始前の想定）。 */
    public void applyStanceTuning(BossStanceTuning tuning) {
        stanceBridge.applyTuning(tuning);
    }

    HuntBossStanceBridge stanceBridge() {
        return stanceBridge;
    }

    public double incomingMultiplier() {
        if (kind == HuntKitKind.ASHVALD && ashvaldInvulnerable) {
            return 0.0d;
        }
        if (kind == HuntKitKind.ASHVALD && isAshvaldStaggered()) {
            return AshvaldStanceTracker.STAGGER_DAMAGE_MULTIPLIER;
        }
        if (kind != HuntKitKind.ASHVALD) {
            return stanceBridge.incomingMultiplier(stanceBridge.monoMsNow());
        }
        return 1.0d;
    }

    /** 体勢ビューを公開する（状態変化時・tick 時）。Ashvald は可視化専用写像。 */
    public void publishStanceView() {
        if (closed) {
            return;
        }
        try {
            if (kind == HuntKitKind.ASHVALD) {
                publishAshvaldStanceView(System.currentTimeMillis());
            } else {
                BossStanceRegistry.publish(bossId, stanceBridge.snapshotNow());
            }
        } catch (RuntimeException ignored) {
            // レジストリ公開の失敗で戦闘を止めない。
        }
    }

    private void publishAshvaldStanceView(long nowWallMs) {
        boolean broken = ashvaldStanceTracker.isStaggered(nowWallMs);
        long remainingMs = 0L;
        if (broken) {
            long started = ashvaldStaggerStartedWallMs > 0L ? ashvaldStaggerStartedWallMs : nowWallMs;
            remainingMs =
                    Math.max(
                            0L,
                            started + AshvaldStanceTracker.STAGGER_DURATION_MS - nowWallMs);
        }
        BossStanceRegistry.publish(
                bossId,
                HuntStanceMath.ashvaldView(
                        kind.id(),
                        ashvaldStanceTracker.currentStance(),
                        ashvaldStanceTracker.maxStance(),
                        broken,
                        remainingMs,
                        stanceBridge.nanoNow()));
    }

    /** Alias of {@link #incomingMultiplier()} (stagger window returns 1.5x). */
    public double incomingDamageMultiplier() {
        return incomingMultiplier();
    }

    public boolean isAshvaldStaggered() {
        return kind == HuntKitKind.ASHVALD
                && ashvaldStanceTracker.isStaggered(System.currentTimeMillis());
    }

    public boolean isAshvaldStaggered(long nowMs) {
        return kind == HuntKitKind.ASHVALD && ashvaldStanceTracker.isStaggered(nowMs);
    }

    public AshvaldStanceTracker ashvaldStanceTracker() {
        return ashvaldStanceTracker;
    }

    // ---- B-275 共通体勢（非 Ashvald）＋固有深化の入口 ----

    private void logStanceGain(
            BossStanceTracker.GainKind gainKind, boolean weak, BossStanceTracker.GainResult result) {
        for (String line : stanceBridge.drainTransitionDebugLines()) {
            HuntDebug.line(plugin, line);
        }
        HuntDebug.line(plugin, HuntStanceMath.gainDebugLine(kind.id(), gainKind, weak, result));
    }

    private void afterStanceGain(BossStanceTracker.GainResult result, Player player) {
        publishStanceView();
        if (result != null && result.breakStarted()) {
            LivingEntity boss = null;
            try {
                boss = bossOrNull();
            } catch (RuntimeException ignored) {
                boss = null;
            }
            warnNear(boss, "体勢崩し！", "3秒間 ダメージ1.5倍の好機！");
            if (player != null) {
                flashLegacyHud(player, "体勢崩し！ 3秒間 与ダメ1.5倍！");
            }
        }
    }

    /**
     * 非 Ashvald ボスへのヒット蓄積（§3.3-3）。弱点判定は元素一致。ニッキルム背面×2・帯電追加、
     * イグニス氷冷却、グラキエス炎氷牢減少もここで処理する。
     */
    public void onBossStanceHit(Player attacker, LivingEntity boss, BossElement element) {
        if (closed || kind == HuntKitKind.ASHVALD || attacker == null || boss == null) {
            return;
        }
        boolean weak = stanceBridge.isWeakness(element);
        double multiplier = 1.0d;
        if (kind == HuntKitKind.NIKILLUM && stanceBridge.isBeamActive()) {
            try {
                Vector facing = flatDir(boss.getLocation());
                Vector toAttacker =
                        attacker.getLocation().toVector().subtract(boss.getLocation().toVector());
                toAttacker.setY(0);
                boolean behind =
                        HuntStanceMath.isBehind(facing.getX(), facing.getZ(), toAttacker.getX(), toAttacker.getZ());
                multiplier = stanceBridge.hitMultiplier(behind);
            } catch (RuntimeException ignored) {
                multiplier = 1.0d;
            }
        }
        long monoMs = stanceBridge.monoMsNow();
        BossStanceTracker.GainResult result = stanceBridge.applyHit(weak, multiplier, monoMs);
        logStanceGain(
                weak ? BossStanceTracker.GainKind.WEAK : BossStanceTracker.GainKind.NORMAL, weak, result);
        afterStanceGain(result, attacker);
        if (kind == HuntKitKind.NIKILLUM
                && element == BossElement.LIGHTNING
                && stanceBridge.tryConsumeChargedBonus(element, stanceBridge.monoMsNow())) {
            BossStanceTracker.GainResult extra =
                    stanceBridge.applyCustom(
                            HuntBossStanceBridge.NIKILLUM_CHARGED_BONUS, stanceBridge.monoMsNow());
            logStanceGain(BossStanceTracker.GainKind.CUSTOM, true, extra);
            afterStanceGain(extra, attacker);
            if (extra.gained() > 0.0d) {
                HuntDebug.line(
                        plugin,
                        HuntStanceMath.deepeningDebugLine(
                                kind.id(), "nikillum_charged_bonus", "amount=4.0"));
            }
        }
        if (kind == HuntKitKind.IGNIS_REX && element == BossElement.ICE) {
            coolLavaNear(attacker);
        }
        if (kind == HuntKitKind.GLACIES_MECH && element == BossElement.FIRE) {
            damagePrisonByFire();
        }
    }

    /** 非 Ashvald のジャスト回避蓄積（既存パリィ経路から）。Ashvald は既存経路のみ。 */
    public void onPlayerJustDodged(Player player) {
        if (closed || kind == HuntKitKind.ASHVALD || player == null) {
            return;
        }
        BossStanceTracker.GainResult result =
                stanceBridge.applyJustDodge(stanceBridge.monoMsNow());
        logStanceGain(BossStanceTracker.GainKind.JUST_DODGE, false, result);
        afterStanceGain(result, player);
    }

    /** カウンター蓄積（BossStanceSignals から、アクティブボス一致時のみ）。 */
    public void onStanceCounter() {
        if (closed || kind == HuntKitKind.ASHVALD) {
            return;
        }
        BossStanceTracker.GainResult result = stanceBridge.applyCounter(stanceBridge.monoMsNow());
        logStanceGain(BossStanceTracker.GainKind.COUNTER, false, result);
        afterStanceGain(result, null);
    }

    // ---- 深化フィールド（Bukkit 表示付きラッパー） ----

    private void startSpikeFieldTask() {
        if (spikeFieldTask == null && plugin != null) {
            spikeFieldTask =
                    plugin.getServer()
                            .getScheduler()
                            .runTaskTimer(plugin, this::tickSpikeField, 10L, 10L);
        }
    }

    private void stopSpikeFieldTask() {
        if (spikeFieldTask != null) {
            spikeFieldTask.cancel();
            spikeFieldTask = null;
        }
    }

    private void spawnSpikeFloors(Location origin, Vector dir) {
        long now = System.currentTimeMillis();
        for (double dist : new double[] {3.5d, 6.5d, 9.5d}) {
            Location at =
                    origin.clone().add(dir.getX() * dist, 0, dir.getZ() * dist);
            HuntChogathSpikeField.Floor floor = spikeField.spawn(at.getX(), at.getY(), at.getZ(), now);
            spikeLocations.put(floor.id(), at.clone());
            spikeZones.put(
                    floor.id(),
                    HuntGroundAoE.spawn(HuntGroundAoE.ZoneSpec.circle(at, HuntChogathSpikeField.RADIUS)));
        }
        startSpikeFieldTask();
    }

    private void tickSpikeField() {
        if (closed) {
            stopSpikeFieldTask();
            return;
        }
        long now = System.currentTimeMillis();
        // 先に失効分を prune して Zone を必ず close する（pollDue は削除しない）。
        for (HuntChogathSpikeField.Floor expired : spikeField.pruneExpired(now)) {
            HuntGroundAoE.Zone zone = spikeZones.remove(expired.id());
            if (zone != null) {
                zone.close();
            }
            spikeLocations.remove(expired.id());
        }
        for (HuntChogathSpikeField.DamageDue due : spikeField.pollDue(now)) {
            Location at = spikeLocations.get(due.floor().id());
            if (at == null) {
                continue;
            }
            for (Player p : nearby(at, HuntChogathSpikeField.RADIUS)) {
                Location pl = p.getLocation();
                if (Math.abs(pl.getY() - at.getY()) <= 3.0d
                        && spikeField.contains(pl.getX(), pl.getZ(), due.floor())) {
                    applyMitigatedDamage(p, at, HuntChogathSpikeField.DAMAGE, false);
                }
            }
        }
        if (spikeField.isEmpty(now)) {
            stopSpikeFieldTask();
        }
    }

    private void startLavaFieldTask() {
        if (lavaFieldTask == null && plugin != null) {
            lavaFieldTask =
                    plugin.getServer()
                            .getScheduler()
                            .runTaskTimer(plugin, this::tickLavaField, 10L, 10L);
        }
    }

    private void stopLavaFieldTask() {
        if (lavaFieldTask != null) {
            lavaFieldTask.cancel();
            lavaFieldTask = null;
        }
    }

    private void spawnLavaFloors(Location origin, Vector dir) {
        long now = System.currentTimeMillis();
        for (double dist : new double[] {4.0d, 7.0d, 10.0d}) {
            Location at = origin.clone().add(dir.getX() * dist, 0, dir.getZ() * dist);
            HuntIgnisLavaField.Floor floor = lavaField.spawn(at.getX(), at.getY(), at.getZ(), now);
            lavaLocations.put(floor.id(), at.clone());
            lavaZones.put(
                    floor.id(),
                    HuntGroundAoE.spawn(HuntGroundAoE.ZoneSpec.circle(at, HuntIgnisLavaField.RADIUS)));
        }
        startLavaFieldTask();
    }

    private void tickLavaField() {
        if (closed) {
            stopLavaFieldTask();
            return;
        }
        long now = System.currentTimeMillis();
        // 先に失効分を prune して Zone を必ず close する（pollDue は削除しない）。
        for (HuntIgnisLavaField.Floor expired : lavaField.pruneExpired(now)) {
            HuntGroundAoE.Zone zone = lavaZones.remove(expired.id());
            if (zone != null) {
                zone.close();
            }
            lavaLocations.remove(expired.id());
        }
        for (HuntIgnisLavaField.DamageDue due : lavaField.pollDue(now)) {
            Location at = lavaLocations.get(due.floor().id());
            if (at == null) {
                continue;
            }
            for (Player p : nearby(at, HuntIgnisLavaField.RADIUS)) {
                Location pl = p.getLocation();
                if (Math.abs(pl.getY() - at.getY()) <= 3.0d
                        && lavaField.contains(pl.getX(), pl.getZ(), due.floor())) {
                    applyMitigatedDamage(p, at, HuntIgnisLavaField.DAMAGE, false);
                    p.setFireTicks(Math.max(p.getFireTicks(), 20));
                }
            }
        }
        if (lavaField.isEmpty(now)) {
            stopLavaFieldTask();
        }
    }

    private void coolLavaNear(Player attacker) {
        try {
            Location at = attacker.getLocation();
            lavaField
                    .coolNearest(at.getX(), at.getZ(), System.currentTimeMillis())
                    .ifPresent(
                            floor -> {
                                Location loc = lavaLocations.get(floor.id());
                                if (loc != null) {
                                    HuntGroundAoE.Zone old = lavaZones.remove(floor.id());
                                    if (old != null) {
                                        old.close();
                                    }
                                    lavaZones.put(
                                            floor.id(),
                                            HuntGroundAoE.spawn(
                                                    HuntGroundAoE.ZoneSpec.donut(
                                                            loc,
                                                            HuntIgnisLavaField.RADIUS,
                                                            HuntIgnisLavaField.RADIUS + 0.75d)));
                                }
                                flashLegacyHud(attacker, "溶岩床を冷却した！");
                                HuntDebug.line(
                                        plugin,
                                        HuntStanceMath.deepeningDebugLine(
                                                kind.id(), "lava_cooled", "floor=" + floor.id()));
                            });
        } catch (RuntimeException ignored) {
            // ロケーション取得失敗時は冷却しない。
        }
    }

    private void damagePrisonByFire() {
        List<UUID> freed = prisonField.damageByFireHit(System.currentTimeMillis());
        for (UUID id : freed) {
            releasePrisonEffects(id, "炎で氷牢が砕けた！");
            HuntDebug.line(
                    plugin,
                    HuntStanceMath.deepeningDebugLine(
                            kind.id(), "prison_released", "reason=fire player=" + id));
        }
    }

    /** 他プレイヤーの攻撃を氷殻が肩代わりした。適用したら true（イベントは呼び出し側でキャンセル）。 */
    public boolean onPrisonShellHit(UUID targetId, UUID attackerId) {
        if (closed || kind != HuntKitKind.GLACIES_MECH || targetId == null || attackerId == null) {
            return false;
        }
        if (targetId.equals(attackerId)) {
            return false;
        }
        HuntGlaciesPrisonField.HitResult result =
                prisonField.damageByShellHit(targetId, System.currentTimeMillis());
        if (!result.applied()) {
            return false;
        }
        if (result.freed()) {
            releasePrisonEffects(targetId, "氷牢が砕けた！");
            HuntDebug.line(
                    plugin,
                    HuntStanceMath.deepeningDebugLine(
                            kind.id(), "prison_released", "reason=shell player=" + targetId));
        }
        return true;
    }

    /** 右クリックによる氷殻への攻撃。適用したら true。 */
    public boolean onPrisonInteractHit(UUID targetId, UUID attackerId) {
        if (closed || kind != HuntKitKind.GLACIES_MECH || targetId == null || attackerId == null) {
            return false;
        }
        HuntGlaciesPrisonField.HitResult result =
                prisonField.damageByInteract(targetId, attackerId, System.currentTimeMillis());
        if (!result.applied()) {
            return false;
        }
        if (result.freed()) {
            releasePrisonEffects(targetId, "氷牢が砕けた！");
            HuntDebug.line(
                    plugin,
                    HuntStanceMath.deepeningDebugLine(
                            kind.id(), "prison_released", "reason=interact player=" + targetId));
        }
        return true;
    }

    private void releasePrisonEffects(UUID playerId, String message) {
        Player p = Bukkit.getPlayer(playerId);
        if (p == null || !p.isOnline()) {
            return;
        }
        p.setFreezeTicks(0);
        p.removePotionEffect(PotionEffectType.SLOWNESS);
        p.removePotionEffect(PotionEffectType.MINING_FATIGUE);
        flashLegacyHud(p, message);
        try {
            HuntFx.cryoPrisonBurst(plugin, p.getLocation(), 3.6d);
        } catch (RuntimeException ignored) {
            // 演出の失敗で解除自体を止めない。
        }
    }

    public String ashvaldPhaseLabel() {
        return ashvaldPhase >= 2 ? "第2形態・溶鉄覚醒" : "第1形態・黒鉄の覇王";
    }

    public boolean hardened() {
        return false;
    }

    public String hudHint() {
        if (kind == HuntKitKind.NIKILLUM && stanceBridge.isChargedActive()) {
            return "帯電中！雷で追加蓄積";
        }
        if (telegraph.has(HuntTelegraph.Kind.LANDING)) {
            return "着地の外へ";
        }
        if ("inferno_nova".equals(casting) && telegraph.has(HuntTelegraph.Kind.SLAM)) {
            return "緑の安全リング(7〜12m)へ";
        }
        if ("blizzard_ring".equals(casting) && telegraph.has(HuntTelegraph.Kind.SWEEP)) {
            return "ボスの内側(6m以内)へ";
        }
        if (telegraph.has(HuntTelegraph.Kind.SLAM)) {
            return "円の外へ";
        }
        if (telegraph.has(HuntTelegraph.Kind.SWEEP)) {
            return "横に避けて";
        }
        if (telegraph.has(HuntTelegraph.Kind.THRUST)) {
            return "横歩き";
        }
        return "職スキルが正解";
    }

    static boolean shouldUnlock(
            boolean closed, boolean busy, int currentGen, int expectedGen, boolean live) {
        return !closed && busy && currentGen == expectedGen && live;
    }

    static Location clampBlinkLanding(
            Location arenaCenter, Location candidate, double arenaRadius, double arenaHeight) {
        if (arenaCenter == null || candidate == null) {
            return candidate;
        }
        Location clamped = HuntArena.clampBoss(arenaCenter, candidate, arenaRadius, arenaHeight);
        clamped.setY(arenaCenter.getY());
        return clamped;
    }

    static Location clampAddSpawn(
            Location arenaCenter, Location candidate, double arenaRadius, double arenaHeight) {
        if (arenaCenter == null || candidate == null) {
            return candidate;
        }
        double safeRadius = Math.max(4.0d, arenaRadius - 2.0d);
        Location clamped = HuntArena.clamp(arenaCenter, candidate, safeRadius, arenaHeight);
        clamped.setY(arenaCenter.getY());
        return clamped;
    }

    private Location arenaCenterOrNull() {
        return arenaSupplier.get().orElse(null);
    }

    public void tick(LivingEntity boss, long nowMs) {
        if (!boss.getUniqueId().equals(bossId) || !encounterLive.test(encounterId)) {
            return;
        }
        if (kind == HuntKitKind.ASHVALD) {
            tickAshvald(boss, nowMs);
            publishStanceView();
            return;
        }
        long monoMs = stanceBridge.monoMsNow();
        stanceBridge.tick(monoMs);
        boolean stanceBroken = stanceBridge.isBroken(monoMs);
        for (String line : stanceBridge.drainTransitionDebugLines()) {
            HuntDebug.line(plugin, line);
        }
        publishStanceView();
        long prisonNow = System.currentTimeMillis();
        for (UUID expiredId : prisonField.expire(prisonNow)) {
            releasePrisonEffects(expiredId, "氷牢が自然に解けた！");
            HuntDebug.line(
                    plugin,
                    HuntStanceMath.deepeningDebugLine(
                            kind.id(), "prison_expired", "player=" + expiredId));
        }
        for (UUID imprisonedId : prisonField.imprisonedIds(prisonNow)) {
            if (Bukkit.getPlayer(imprisonedId) == null) {
                prisonField.release(imprisonedId);
            }
        }
        double max = Math.max(1.0d, boss.getMaxHealth());
        HuntPhase next = HuntPhase.of(boss.getHealth() / max);
        if (next != phase) {
            phase = next;
            Bukkit.broadcast(
                    Component.text("[Hunt] " + kind.displayName() + " が " + phase.displayJa() + " に入った", NamedTextColor.RED));
            warnNear(boss, "形態変化: " + phase.displayJa(), "技が増える。横に歩く");
            HuntFx.phaseShift(boss.getLocation());
            if (phase == HuntPhase.THREE) {
                enrage(boss);
            }
        }
        if (nowMs >= nextSummonMs) {
            summonWave(boss);
            nextSummonMs = nowMs + phase.summonCdSeconds() * 1000L;
        }
        if (!busy && !stanceBroken && nowMs >= recoverUntilMs) {
            switch (kind) {
                case CHOGATH -> startChogath(boss, HuntChogathMove.pick(phase));
                case IGNIS_REX -> startIgnis(boss, HuntIgnisMove.pick(phase));
                case GLACIES_MECH -> startGlacies(boss, HuntGlaciesMove.pick(phase));
                case NIKILLUM -> startMove(boss, HuntMove.pick(phase));
                case ASHVALD -> startAshvald(boss, HuntAshvaldMove.pick(ashvaldPhase));
            }
        }
    }

    public boolean answer(Player caster, JobSkillType skill) {
        return switch (skill) {
            case WOODCUTTER -> sweepAdds(caster);
            case MINER -> interruptBeam(caster);
            case DIGGER -> interruptBlink(caster);
            case BUILDER -> brace(caster);
            case FARMER -> plantHeal(caster);
            case FISHERMAN -> clumpAdds(caster);
            case HUNTER -> bait(caster);
            case EXPLORER -> reveal(caster);
            case CRAFTER, GENERIC -> personalSurvive(caster);
            case WEAPONSMITH -> smithWindow(caster);
            case ENCHANTER -> enchanterCover(caster);
            case BREWER -> cleanse(caster);
        };
    }

    private void startMove(LivingEntity boss, HuntMove move) {
        busy = true;
        freezeCast(boss, true);
        casting = move.name().toLowerCase(Locale.ROOT);
        int gen = ++moveGen;
        Player focus = nearestPlayer(boss);
        boolean blink =
                focus != null
                        && HuntAim.shouldBlink(
                                HuntAim.horizontalDist(boss.getLocation(), focus.getLocation()));
        long failsafe = (blink ? HuntAim.TELEGRAPH_TICKS : 0L) + move.clipTicks() + 20L;
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (busy && moveGen == gen) {
                                releaseLock();
                            }
                        },
                        failsafe);
        if (blink) {
            logStart(boss, casting, focus, true);
            blinkThen(boss, focus, move, gen);
            return;
        }
        if (focus != null) {
            HuntAim.face(boss, focus.getLocation());
        }
        logStart(boss, casting, focus, false);
        beginArt(boss, move);
    }

    private void startChogath(LivingEntity boss, HuntChogathMove move) {
        busy = true;
        freezeCast(boss, true);
        casting = move.name().toLowerCase(Locale.ROOT);
        int gen = ++moveGen;
        Player focus = nearestPlayer(boss);
        boolean blink =
                focus != null
                        && HuntAim.shouldBlink(
                                HuntAim.horizontalDist(boss.getLocation(), focus.getLocation()));
        long failsafe = (blink ? HuntAim.TELEGRAPH_TICKS : 0L) + move.clipTicks() + 20L;
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (busy && moveGen == gen) {
                                releaseLock();
                            }
                        },
                        failsafe);
        if (blink) {
            logStart(boss, casting, focus, true);
            blinkThenChogath(boss, focus, move, gen);
            return;
        }
        if (focus != null) {
            HuntAim.face(boss, focus.getLocation());
        }
        logStart(boss, casting, focus, false);
        beginChogath(boss, move);
    }

    private void blinkThen(LivingEntity boss, Player focus, HuntMove move, int gen) {
        Location land =
                clampBlinkLanding(
                        arenaCenterOrNull(),
                        HuntAim.landing(boss.getLocation(), focus.getLocation()),
                        arenaRadius,
                        arenaHeight);
        warnNear(boss, "瞬移", "着地の円から出て");
        HuntCues.BLINK.play(plugin, boss, HuntAim.TELEGRAPH_TICKS);
        HuntFx.blinkWindup(boss.getLocation(), land);
        telegraph.start(
                land,
                HuntAim.LANDING_RADIUS,
                HuntAim.TELEGRAPH_TICKS,
                Particle.PORTAL,
                HuntTelegraph.Kind.LANDING,
                true,
                () -> {
                    if (!busy || moveGen != gen || !encounterLive.test(encounterId)) {
                        return;
                    }
                    LivingEntity living = bossOrNull();
                    if (living == null) {
                        releaseLock();
                        return;
                    }
                    HuntBetterModel.snap(living);
                    living.teleport(land);
                    HuntBetterModel.resync(living);
                    Player still = focus.isOnline() ? focus : nearestPlayer(living);
                    if (still != null) {
                        HuntAim.face(living, still.getLocation());
                    }
                    HuntFx.blinkArrive(land);
                    freezeCast(living, true);
                    beginArt(living, move);
                });
    }

    private void beginArt(LivingEntity boss, HuntMove move) {
        move.cue().play(plugin, boss, move.clipTicks());
        switch (move) {
            case SLASH -> slash(boss, false);
            case SPIN -> spin(boss);
            case BEAM -> beam(boss, false);
            case COMBO -> combo(boss);
        }
    }

    private void blinkThenChogath(LivingEntity boss, Player focus, HuntChogathMove move, int gen) {
        Location land =
                clampBlinkLanding(
                        arenaCenterOrNull(),
                        HuntAim.landing(boss.getLocation(), focus.getLocation()),
                        arenaRadius,
                        arenaHeight);
        warnNear(boss, "瞬移", "着地の円から出て");
        HuntCues.BLINK.play(plugin, boss, HuntAim.TELEGRAPH_TICKS);
        HuntFx.blinkWindup(boss.getLocation(), land);
        telegraph.start(
                land,
                HuntAim.LANDING_RADIUS,
                HuntAim.TELEGRAPH_TICKS,
                Particle.PORTAL,
                HuntTelegraph.Kind.LANDING,
                true,
                () -> {
                    if (!busy || moveGen != gen || !encounterLive.test(encounterId)) {
                        return;
                    }
                    LivingEntity living = bossOrNull();
                    if (living == null) {
                        releaseLock();
                        return;
                    }
                    HuntBetterModel.snap(living);
                    living.teleport(land);
                    HuntBetterModel.resync(living);
                    Player still = focus.isOnline() ? focus : nearestPlayer(living);
                    if (still != null) {
                        HuntAim.face(living, still.getLocation());
                    }
                    HuntFx.blinkArrive(land);
                    freezeCast(living, true);
                    beginChogath(living, move);
                });
    }

    private void beginChogath(LivingEntity boss, HuntChogathMove move) {
        move.cue().play(plugin, boss, move.clipTicks());
        switch (move) {
            case RUPTURE -> rupture(boss);
            case SPIKES -> spikes(boss);
            case SCREAM -> scream(boss);
            case FEAST -> feast(boss);
        }
    }

    /** Rupture 1.25s — ground spike CIRCLE at 0.5s. */
    private void rupture(LivingEntity boss) {
        Player focus = nearestPlayer(boss);
        Location origin = focus != null ? focus.getLocation().clone() : boss.getLocation().clone();
        warnNear(boss, "地割れ", "円の外へ");
        HuntFx.ruptureWindup(plugin, origin, 4.2);
        HuntGroundAoE.ZoneSpec spec = HuntGroundAoE.ZoneSpec.circle(origin, 4.2);
        telegraph.startZone(
                spec,
                10,
                Particle.CRIT,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> zoneImpact(
                        spec,
                        7.5,
                        true,
                        () -> HuntFx.ruptureSpikesBurst(plugin, origin, 4.2),
                        null));
        unlockAfter(HuntChogathMove.RUPTURE.clipTicks());
    }

    /** Vorpal Spikes 1.92s — CONE of spikes. */
    private void spikes(LivingEntity boss) {
        Location origin = boss.getLocation().clone();
        Vector dir = flatDir(origin);
        warnNear(boss, "棘", "横に一歩");
        HuntFx.spikesWindup(plugin, origin, dir);
        HuntGroundAoE.ZoneSpec spec = HuntGroundAoE.ZoneSpec.cone(origin, dir.getX(), dir.getZ(), 11.0, 42.0);
        telegraph.startZone(
                spec,
                12,
                Particle.FLAME,
                HuntTelegraph.Kind.SWEEP,
                true,
                () -> {
                    zoneImpact(
                            spec,
                            5.5,
                            false,
                            () -> HuntFx.abyssalSlashImpact(plugin, origin, dir, 11.0, 42.0),
                            null);
                    spawnSpikeFloors(origin, dir);
                });
        unlockAfter(HuntChogathMove.SPIKES.clipTicks());
    }

    /** Feral Scream 2.88s — CONE shout (THRUST interruptible). Weakness + slowness stand in for silence. */
    private void scream(LivingEntity boss) {
        Location origin = boss.getLocation().clone();
        Vector dir = flatDir(origin);
        warnNear(boss, "雄叫び", "横歩き");
        HuntFx.screamWindup(plugin, origin, dir, 20);
        HuntGroundAoE.ZoneSpec spec = HuntGroundAoE.ZoneSpec.cone(origin, dir.getX(), dir.getZ(), 11.0, 40.0);
        telegraph.startZone(
                spec,
                20,
                Particle.SONIC_BOOM,
                HuntTelegraph.Kind.THRUST,
                true,
                () -> zoneImpact(
                        spec,
                        5.0,
                        false,
                        () -> HuntFx.abyssalSlashImpact(plugin, origin, dir, 11.0, 40.0),
                        p -> {
                            p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 80, 1, false, true, true));
                            p.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, 80, 0, false, true, true));
                        }));
        unlockAfter(HuntChogathMove.SCREAM.clipTicks());
    }

    /** Feast 2.50s — close bite CIRCLE. Extra if the target is low. */
    private void feast(LivingEntity boss) {
        Location origin = boss.getLocation().clone();
        warnNear(boss, "捕食", "離れて");
        HuntFx.feastWindup(plugin, origin);
        HuntGroundAoE.ZoneSpec spec = HuntGroundAoE.ZoneSpec.circle(origin, 3.8);
        telegraph.startZone(
                spec,
                24,
                Particle.FLAME,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> {
                    double dmg = 10.0;
                    LivingEntity liveBoss = bossOrNull();
                    Player focus = nearestPlayer(liveBoss == null ? boss : liveBoss);
                    if (focus != null && focus.getHealth() / Math.max(1.0, focus.getMaxHealth()) < 0.35) {
                        dmg = 16.0;
                    }
                    zoneImpact(
                            spec,
                            dmg,
                            false,
                            () -> HuntFx.feastImpact(plugin, origin, 3.8),
                            null);
                });
        unlockAfter(HuntChogathMove.FEAST.clipTicks());
    }

    private void startIgnis(LivingEntity boss, HuntIgnisMove move) {
        busy = true;
        freezeCast(boss, true);
        casting = move.name().toLowerCase(Locale.ROOT);
        int gen = ++moveGen;
        Player focus = nearestPlayer(boss);
        boolean blink =
                focus != null
                        && HuntAim.shouldBlink(
                                HuntAim.horizontalDist(boss.getLocation(), focus.getLocation()));
        long failsafe = (blink ? HuntAim.TELEGRAPH_TICKS : 0L) + move.clipTicks() + 20L;
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (busy && moveGen == gen) {
                                releaseLock();
                            }
                        },
                        failsafe);
        if (blink) {
            logStart(boss, casting, focus, true);
            blinkThenAction(boss, focus, gen, living -> beginIgnis(living, move));
            return;
        }
        if (focus != null) {
            HuntAim.face(boss, focus.getLocation());
        }
        logStart(boss, casting, focus, false);
        beginIgnis(boss, move);
    }

    private void blinkThenAction(
            LivingEntity boss, Player focus, int gen, java.util.function.Consumer<LivingEntity> next) {
        Location land =
                clampBlinkLanding(
                        arenaCenterOrNull(),
                        HuntAim.landing(boss.getLocation(), focus.getLocation()),
                        arenaRadius,
                        arenaHeight);
        warnNear(boss, "瞬移", "着地の円から出て");
        HuntCues.BLINK.play(plugin, boss, HuntAim.TELEGRAPH_TICKS);
        HuntFx.blinkWindup(boss.getLocation(), land);
        telegraph.start(
                land,
                HuntAim.LANDING_RADIUS,
                HuntAim.TELEGRAPH_TICKS,
                Particle.PORTAL,
                HuntTelegraph.Kind.LANDING,
                true,
                () -> {
                    if (!busy || moveGen != gen || !encounterLive.test(encounterId)) {
                        return;
                    }
                    LivingEntity living = bossOrNull();
                    if (living == null) {
                        releaseLock();
                        return;
                    }
                    HuntBetterModel.snap(living);
                    living.teleport(land);
                    HuntBetterModel.resync(living);
                    Player still = focus.isOnline() ? focus : nearestPlayer(living);
                    if (still != null) {
                        HuntAim.face(living, still.getLocation());
                    }
                    HuntFx.blinkArrive(land);
                    freezeCast(living, true);
                    next.accept(living);
                });
    }

    private void beginIgnis(LivingEntity boss, HuntIgnisMove move) {
        move.cue().play(plugin, boss, move.clipTicks());
        switch (move) {
            case FLAME_SWEEP -> flameSweep(boss);
            case TAIL_WHIP -> tailWhip(boss);
            case METEOR_STOMP -> meteorStomp(boss);
            case INFERNO_NOVA -> infernoNova(boss);
        }
    }

    /** 炎竜ブレス掃射 — wide CONE flame breath. */
    private void flameSweep(LivingEntity boss) {
        Location origin = boss.getLocation().clone();
        Vector dir = flatDir(origin);
        warnNear(boss, "炎竜ブレス掃射", "側面へ退避");
        HuntFx.flameSweepWindup(plugin, origin, dir);
        HuntGroundAoE.ZoneSpec spec = HuntGroundAoE.ZoneSpec.cone(origin, dir.getX(), dir.getZ(), 12.5, 42.0);
        telegraph.startZone(
                spec,
                20,
                Particle.FLAME,
                HuntTelegraph.Kind.SWEEP,
                true,
                () -> {
                    zoneImpact(
                            spec,
                            7.5,
                            false,
                            () -> HuntFx.flameSweepImpact(plugin, origin, dir, 12.5, 42.0),
                            p -> p.setFireTicks(Math.max(p.getFireTicks(), 60)));
                    spawnLavaFloors(origin, dir);
                });
        unlockAfter(HuntIgnisMove.FLAME_SWEEP.clipTicks());
    }

    /** 紅蓮尾撃 — 360° knockback CIRCLE tail sweep. */
    private void tailWhip(LivingEntity boss) {
        Location origin = boss.getLocation().clone();
        warnNear(boss, "紅蓮尾撃", "360°吹き飛ばし！離れて");
        HuntFx.tailWhipWindup(plugin, origin, 8.5);
        HuntGroundAoE.ZoneSpec spec = HuntGroundAoE.ZoneSpec.circle(origin, 8.5);
        telegraph.startZone(
                spec,
                18,
                Particle.LAVA,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> zoneImpact(
                        spec,
                        7.5,
                        true,
                        () -> HuntFx.ignisShockwaveImpact(plugin, origin, 8.5, true),
                        null));
        unlockAfter(HuntIgnisMove.TAIL_WHIP.clipTicks());
    }

    /** メテオストンプ〔70%〕 — staggered multi-CIRCLE meteor drops with 3D falling meteors. */
    private void meteorStomp(LivingEntity boss) {
        Location center = boss.getLocation().clone();
        warnNear(boss, "メテオストンプ", "連続隕石！着弾円から出て");
        List<Location> targets = new ArrayList<>();
        Player focus = nearestPlayer(boss);
        if (focus != null) {
            targets.add(focus.getLocation().clone());
        }
        for (int i = 0; i < 4; i++) {
            double angle = (Math.PI * 0.5 * i) + Math.toRadians(25);
            double dist = 6.5 + (i % 2) * 5.0;
            targets.add(center.clone().add(Math.cos(angle) * dist, 0, Math.sin(angle) * dist));
        }
        int idx = 0;
        for (Location drop : targets) {
            int delay = 22 + idx * 4;
            HuntFx.meteorStompWindup(plugin, drop, 3.6, delay);
            HuntGroundAoE.ZoneSpec spec = HuntGroundAoE.ZoneSpec.circle(drop, 3.6);
            telegraph.startZone(
                    spec,
                    delay,
                    Particle.FLAME,
                    HuntTelegraph.Kind.SLAM,
                    true,
                    () -> zoneImpact(
                            spec,
                            8.0,
                            false,
                            () -> HuntFx.ignisShockwaveImpact(plugin, drop, 3.6, false),
                            p -> p.setFireTicks(Math.max(p.getFireTicks(), 50))));
            // 二段予兆: 着弾 10t 前から内側確定リングを表示する（ダメージは外環のまま）。
            // HuntGroundAoE の表示予算（160）を消費しないようパーティクルで描画する。
            if (delay > 10) {
                Location dropAt = drop.clone();
                int[] remainingTicks = {10};
                org.bukkit.scheduler.BukkitTask[] ringTask = new org.bukkit.scheduler.BukkitTask[1];
                ringTask[0] =
                        plugin.getServer()
                                .getScheduler()
                                .runTaskTimer(
                                        plugin,
                                        () -> {
                                            try {
                                                if (closed || !encounterLive.test(encounterId)) {
                                                    ringTask[0].cancel();
                                                    return;
                                                }
                                                HuntTelegraph.drawStatic(dropAt, 1.8d, Particle.FLAME, 20);
                                                if (--remainingTicks[0] <= 0) {
                                                    ringTask[0].cancel();
                                                }
                                            } catch (RuntimeException ignored) {
                                                if (ringTask[0] != null) {
                                                    ringTask[0].cancel();
                                                }
                                            }
                                        },
                                        delay - 10L,
                                        1L);
            }
            idx++;
        }
        unlockAfter(HuntIgnisMove.METEOR_STOMP.clipTicks());
    }

    /** インフェルノノヴァ〔40%〕 — safe-band DONUT: green safe ring (7..12m), red inner (0..7m) & outer (12..24m) blast. */
    private void infernoNova(LivingEntity boss) {
        Location origin = boss.getLocation().clone();
        double safeInner = 7.0;
        double safeOuter = 12.0;
        double outerRadius = 24.0;
        int warnTicks = 34;
        warnNear(boss, "インフェルノノヴァ", "緑の安全リング(7〜12m)へ退避！");
        HuntFx.infernoNovaWindup(plugin, origin, safeInner, safeOuter, warnTicks);
        HuntGroundAoE.ZoneSpec spec =
                HuntGroundAoE.ZoneSpec.safeBandDonut(origin, safeInner, safeOuter, outerRadius);
        telegraph.startZone(
                spec,
                warnTicks,
                Particle.LAVA,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> {
                    if (!encounterLive.test(encounterId)) {
                        return;
                    }
                    HuntFx.infernoNovaImpact(plugin, origin, safeInner, safeOuter);
                    for (Player p : nearby(origin, outerRadius + 4.0)) {
                        Location pl = p.getLocation();
                        if (Math.abs(pl.getY() - origin.getY()) > 6.0d) {
                            continue;
                        }
                        if (spec.containsSafe(pl.getX(), pl.getZ())) {
                            flashLegacyHud(p, "安全リングでノヴァを回避！");
                            continue;
                        }
                        if (spec.contains(pl)) {
                            applyMitigatedDamage(p, origin, 11.0, false);
                            p.setFireTicks(Math.max(p.getFireTicks(), 80));
                        }
                    }
                    detonateAddsInZone(spec);
                });
        unlockAfter(HuntIgnisMove.INFERNO_NOVA.clipTicks());
    }

    private void startGlacies(LivingEntity boss, HuntGlaciesMove move) {
        busy = true;
        freezeCast(boss, true);
        casting = move.name().toLowerCase(Locale.ROOT);
        int gen = ++moveGen;
        Player focus = nearestPlayer(boss);
        boolean blink =
                focus != null
                        && HuntAim.shouldBlink(
                                HuntAim.horizontalDist(boss.getLocation(), focus.getLocation()));
        long failsafe = (blink ? HuntAim.TELEGRAPH_TICKS : 0L) + move.clipTicks() + 20L;
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (busy && moveGen == gen) {
                                releaseLock();
                            }
                        },
                        failsafe);
        if (blink) {
            logStart(boss, casting, focus, true);
            blinkThenAction(boss, focus, gen, living -> beginGlacies(living, move));
            return;
        }
        if (focus != null) {
            HuntAim.face(boss, focus.getLocation());
        }
        logStart(boss, casting, focus, false);
        beginGlacies(boss, move);
    }

    private void beginGlacies(LivingEntity boss, HuntGlaciesMove move) {
        move.cue().play(plugin, boss, move.clipTicks());
        switch (move) {
            case FROST_LANCE -> frostLance(boss);
            case CRYO_PRISON -> cryoPrison(boss);
            case BLIZZARD_RING -> blizzardRing(boss);
            case ABSOLUTE_ZERO -> absoluteZero(boss);
        }
    }

    /** 氷槍三連射 — 3-shot LINE barrage (interruptible by Miner THRUST). */
    private void frostLance(LivingEntity boss) {
        int gen = moveGen;
        warnNear(boss, "氷槍三連射", "直線3連射！横に避けて");
        for (int volley = 0; volley < 3; volley++) {
            long delay = volley * 10L;
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (!busy || moveGen != gen || !encounterLive.test(encounterId)) {
                                    return;
                                }
                                LivingEntity living = bossOrNull();
                                if (living == null) {
                                    return;
                                }
                                Player target = nearestPlayer(living);
                                if (target != null) {
                                    HuntAim.face(living, target.getLocation());
                                }
                                Location origin = living.getLocation().clone();
                                Vector dir = flatDir(origin);
                                HuntFx.frostLanceWindup(plugin, origin, dir, 14);
                                HuntGroundAoE.ZoneSpec spec =
                                        HuntGroundAoE.ZoneSpec.line(origin, dir.getX(), dir.getZ(), 16.5, 1.9);
                                telegraph.startZone(
                                        spec,
                                        14,
                                        Particle.SNOWFLAKE,
                                        HuntTelegraph.Kind.THRUST,
                                        true,
                                        () -> zoneImpact(
                                                spec,
                                                6.5,
                                                false,
                                                () -> HuntFx.frostLanceFire(plugin, origin, dir, 16.5),
                                                p -> {
                                                    p.setFreezeTicks(Math.max(p.getFreezeTicks(), 100));
                                                    p.addPotionEffect(
                                                            new PotionEffect(
                                                                    PotionEffectType.SLOWNESS, 60, 1, false, true, true));
                                                }));
                            },
                            delay);
        }
        unlockAfter(HuntGlaciesMove.FROST_LANCE.clipTicks());
    }

    /** 氷牢拘束 — target cryo cage CIRCLE with rising ice spires, freeze + slow. */
    private void cryoPrison(LivingEntity boss) {
        Player focus = nearestPlayer(boss);
        Location origin = focus != null ? focus.getLocation().clone() : boss.getLocation().clone();
        warnNear(boss, "氷牢拘束", "円の外へ（凍結は醸造で解除）");
        HuntFx.cryoPrisonWindup(plugin, origin, 3.6);
        HuntGroundAoE.ZoneSpec spec = HuntGroundAoE.ZoneSpec.circle(origin, 3.6);
        telegraph.startZone(
                spec,
                20,
                Particle.SNOWFLAKE,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> zoneImpact(
                        spec,
                        6.0,
                        false,
                        () -> HuntFx.cryoPrisonBurst(plugin, origin, 3.6),
                        p -> {
                            p.setFreezeTicks(Math.max(p.getFreezeTicks(), 140));
                            p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 100, 2, false, true, true));
                            p.addPotionEffect(new PotionEffect(PotionEffectType.MINING_FATIGUE, 80, 0, false, true, true));
                            prisonField.imprison(p.getUniqueId(), System.currentTimeMillis());
                            flashLegacyHud(p, "氷牢に拘束された！ 炎スキルか仲間の攻撃で砕けます");
                        }));
        unlockAfter(HuntGlaciesMove.CRYO_PRISON.clipTicks());
    }

    /** ブリザードリング〔70%〕 — DONUT blizzard; vivid green safe INSIDE (<= 6.5m), red danger (6.5..18.0m). */
    private void blizzardRing(LivingEntity boss) {
        Location origin = boss.getLocation().clone();
        double safeInner = 6.5;
        double outerRadius = 18.0;
        int warnTicks = 28;
        warnNear(boss, "ブリザードリング", "ボスの内側(6m以内)へ飛び込め！");
        HuntFx.blizzardRingWindup(plugin, origin, safeInner, outerRadius, warnTicks);
        HuntGroundAoE.ZoneSpec spec = HuntGroundAoE.ZoneSpec.donut(origin, safeInner, outerRadius);
        telegraph.startZone(
                spec,
                warnTicks,
                Particle.SNOWFLAKE,
                HuntTelegraph.Kind.SWEEP,
                true,
                () -> {
                    if (!encounterLive.test(encounterId)) {
                        return;
                    }
                    HuntFx.blizzardRingImpact(plugin, origin, safeInner, outerRadius);
                    for (Player p : nearby(origin, outerRadius + 4.0)) {
                        Location pl = p.getLocation();
                        if (Math.abs(pl.getY() - origin.getY()) > 6.0d) {
                            continue;
                        }
                        if (spec.containsSafe(pl.getX(), pl.getZ())) {
                            flashLegacyHud(p, "内側でブリザードを回避！");
                            continue;
                        }
                        if (spec.contains(pl)) {
                            applyMitigatedDamage(p, origin, 9.5, false);
                            p.setFreezeTicks(Math.max(p.getFreezeTicks(), 120));
                            p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 80, 1, false, true, true));
                        }
                    }
                    detonateAddsInZone(spec);
                });
        unlockAfter(HuntGlaciesMove.BLIZZARD_RING.clipTicks());
    }

    /** アブソリュートゼロ〔40%〕 — massive cryo blast CIRCLE; flee outer edge or brace/heal. */
    private void absoluteZero(LivingEntity boss) {
        Location origin = boss.getLocation().clone();
        double radius = 15.0;
        int warnTicks = 38;
        warnNear(boss, "アブソリュートゼロ", "15m外へ退避／支え・回復で耐えろ！");
        HuntFx.absoluteZeroWindup(plugin, origin, radius, warnTicks);
        HuntGroundAoE.ZoneSpec spec = HuntGroundAoE.ZoneSpec.circle(origin, radius);
        telegraph.startZone(
                spec,
                warnTicks,
                Particle.SNOWFLAKE,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> zoneImpact(
                        spec,
                        12.5,
                        true,
                        () -> HuntFx.absoluteZeroImpact(plugin, origin, radius),
                        p -> {
                            p.setFreezeTicks(Math.max(p.getFreezeTicks(), 160));
                            p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 100, 2, false, true, true));
                            p.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, 100, 0, false, true, true));
                        }));
        unlockAfter(HuntGlaciesMove.ABSOLUTE_ZERO.clipTicks());
    }

    private void applyMitigatedDamage(Player p, Location origin, double damage, boolean launch) {
        LivingEntity source = bossOrNull();
        double dealt = damage;
        Integer clutchLeft = clutch.get(p.getUniqueId());
        if (clutchLeft != null && clutchLeft > 0) {
            dealt *= 0.35;
            clutch.remove(p.getUniqueId());
            flashLegacyHud(p, "応急で耐えた");
        } else if (inHealZone(p.getLocation()) || braced(p)) {
            dealt *= 0.55;
        }
        final double hit = dealt;
        logImpact(p, origin, damage, dealt);
        HuntKitDamage.run(() -> p.damage(hit, source));
        if (launch && !braced(p)) {
            Vector push = p.getLocation().toVector().subtract(origin.toVector()).setY(0);
            if (push.lengthSquared() > 1.0e-6) {
                p.setVelocity(push.normalize().multiply(0.95).setY(0.85));
            } else {
                p.setVelocity(new Vector(0, 0.85, 0));
            }
        }
    }

    private void unlockAfter(long delayTicks) {
        unlockAfter(delayTicks, moveGen);
    }

    private void unlockAfter(long delayTicks, int gen) {
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (shouldUnlock(closed, busy, moveGen, gen, encounterLive.test(encounterId))) {
                                releaseLock();
                            }
                        },
                        delayTicks);
    }

    private void releaseLock() {
        busy = false;
        if (closed || !encounterLive.test(encounterId)) {
            return;
        }
        recoverUntilMs = System.currentTimeMillis() + phase.recoverMs();
        LivingEntity boss = bossOrNull();
        if (boss != null) {
            freezeCast(boss, false);
            HuntDebug.line(
                    plugin,
                    "ai kit=" + kind.id() + " move=" + (casting.isEmpty() ? "-" : casting) + " enabled=" + boss.hasAI());
        }
        if (kind == HuntKitKind.ASHVALD) {
            ashvaldSubtitle = defaultAshvaldSubtitle();
            ashvaldFlags &= ~AshvaldCompanionBridge.FLAG_STANCE_BROKEN;
            ashvaldStanceTracker.tick(System.currentTimeMillis());
            if (boss != null) {
                pushAshvaldStateNow(boss);
            }
        }
    }

    /** Stop walking so telegraph rings stay under the mesh. AI returns between casts. */
    private static void freezeCast(LivingEntity boss, boolean freeze) {
        boss.setAI(!freeze);
        if (freeze) {
            Vector v = boss.getVelocity();
            boss.setVelocity(new Vector(0, v.getY(), 0));
        }
    }

    /** のこぶんぶん 1.667s — two-pass CONE saw sweep. Combo clip is shorter. */
    private void slash(LivingEntity boss, boolean fromCombo) {
        int gen = moveGen;
        long chargedToken = stanceBridge.beginCharged();
        // フェイルセーフ: 第2段がキャンセル等で着弾しなくても帯電状態を残さない。
        // トークン不一致（新しい帯電に切り替わった後）は何もしない。
        long secondDelay = fromCombo ? 12L : 15L;
        long secondTelegraph = fromCombo ? 8L : 10L;
        plugin.getServer()
                .getScheduler()
                .runTaskLater(plugin, () -> stanceBridge.endChargedIf(chargedToken), secondDelay + secondTelegraph + 20L);
        Location origin = boss.getLocation().clone();
        Vector dir = flatDir(origin);
        warnNear(boss, "のこぎり（帯電）", "横に一歩・雷で追加蓄積");
        HuntFx.slashWindup(plugin, origin, dir);
        HuntGroundAoE.ZoneSpec firstSpec = HuntGroundAoE.ZoneSpec.cone(origin, dir.getX(), dir.getZ(), 10.5, 48.0);
        telegraph.startZone(
                firstSpec,
                10,
                Particle.FLAME,
                HuntTelegraph.Kind.SWEEP,
                true,
                () -> zoneImpact(
                        firstSpec,
                        6.0,
                        false,
                        () -> HuntFx.abyssalSlashImpact(plugin, origin, dir, 10.5, 48.0),
                        null));
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            boolean secondScheduled = false;
                            try {
                                if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                    return;
                                }
                                LivingEntity living = bossOrNull();
                                if (living == null) {
                                    return;
                                }
                                Location second = living.getLocation().clone();
                                Vector d2 = flatDir(second);
                                HuntGroundAoE.ZoneSpec secondSpec =
                                        HuntGroundAoE.ZoneSpec.cone(second, d2.getX(), d2.getZ(), 10.0, 50.0);
                                telegraph.startZone(
                                        secondSpec,
                                        fromCombo ? 8 : 10,
                                        Particle.FLAME,
                                        HuntTelegraph.Kind.SWEEP,
                                        true,
                                        () -> {
                                            try {
                                                zoneImpact(
                                                        secondSpec,
                                                        5.5,
                                                        false,
                                                        () -> HuntFx.abyssalSlashImpact(plugin, second, d2, 10.0, 50.0),
                                                        null);
                                            } finally {
                                                stanceBridge.endChargedIf(chargedToken);
                                            }
                                        });
                                secondScheduled = true;
                            } finally {
                                if (!secondScheduled) {
                                    stanceBridge.endChargedIf(chargedToken);
                                }
                            }
                        },
                        fromCombo ? 12L : 15L);
        if (!fromCombo) {
            unlockAfter(HuntMove.SLASH.clipTicks());
        }
    }

    /** 回転はさきり 3.0s — 3 sequential CIRCLE spin pulses charging smoothly 0% -> 100%. */
    private void spin(LivingEntity boss) {
        int gen = moveGen;
        Location origin = boss.getLocation().clone();
        warnNear(boss, "回転はさみ", "円の外へ");
        HuntFx.spinWindup(plugin, origin, SPIN_RADIUS);
        HuntGroundAoE.ZoneSpec spec = HuntGroundAoE.ZoneSpec.circle(origin, SPIN_RADIUS);
        telegraph.startZone(
                spec,
                22,
                Particle.CRIT,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> {
                    zoneImpact(
                            spec,
                            7.5,
                            true,
                            () -> HuntFx.abyssalShockwaveImpact(plugin, origin, SPIN_RADIUS, true),
                            null);
                    if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                        return;
                    }
                    telegraph.startZone(
                            spec,
                            12,
                            Particle.CRIT,
                            HuntTelegraph.Kind.SLAM,
                            true,
                            () -> {
                                zoneImpact(
                                        spec,
                                        4.0,
                                        false,
                                        () -> HuntFx.abyssalShockwaveImpact(plugin, origin, SPIN_RADIUS, false),
                                        null);
                                if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                    return;
                                }
                                telegraph.startZone(
                                        spec,
                                        14,
                                        Particle.CRIT,
                                        HuntTelegraph.Kind.SLAM,
                                        true,
                                        () -> zoneImpact(
                                                spec,
                                                4.0,
                                                false,
                                                () -> HuntFx.abyssalShockwaveImpact(plugin, origin, SPIN_RADIUS, false),
                                                null));
                            });
                });
        unlockAfter(HuntMove.SPIN.clipTicks());
    }

    /** すごいビーム 2.625s — straight LINE laser (interruptible by Miner THRUST). */
    private void beam(LivingEntity boss, boolean fromCombo) {
        stanceBridge.beginBeam();
        Location origin = boss.getLocation().clone();
        Vector dir = flatDir(origin);
        warnNear(boss, "ビーム", "横歩き");
        Vector lift = boss.getVelocity();
        boss.setVelocity(new Vector(lift.getX() * 0.2, 0.42, lift.getZ() * 0.2));
        int warnTicks = fromCombo ? 30 : 33;
        HuntFx.beamWindup(plugin, origin, dir, warnTicks);
        HuntGroundAoE.ZoneSpec spec = HuntGroundAoE.ZoneSpec.line(origin, dir.getX(), dir.getZ(), 18.0, 2.2);
        telegraph.startZone(
                spec,
                warnTicks,
                Particle.END_ROD,
                HuntTelegraph.Kind.THRUST,
                true,
                () -> {
                    stanceBridge.endBeam();
                    zoneImpact(
                            spec,
                            8.0,
                            false,
                            () -> HuntFx.abyssalBeamImpact(plugin, origin, dir, 18.0),
                            null);
                });
        if (!fromCombo) {
            unlockAfter(HuntMove.BEAM.clipTicks());
        }
    }

    private List<Player> playersInZone(HuntGroundAoE.ZoneSpec spec) {
        List<Player> out = new ArrayList<>();
        if (spec == null || spec.anchor() == null || spec.anchor().getWorld() == null) {
            return out;
        }
        Location anchor = spec.anchor();
        double searchRadius = spec.boundingRadius() + 4.0d;
        for (Player p : nearby(anchor, searchRadius)) {
            Location pl = p.getLocation();
            if (Math.abs(pl.getY() - anchor.getY()) <= 6.0d && spec.contains(pl)) {
                out.add(p);
            }
        }
        return out;
    }

    private void zoneImpact(
            HuntGroundAoE.ZoneSpec spec,
            double damage,
            boolean launch,
            Runnable fx,
            java.util.function.Consumer<Player> extraEffect) {
        if (!encounterLive.test(encounterId) || spec == null || spec.anchor() == null) {
            return;
        }
        Location origin = spec.anchor();
        if (origin.getWorld() == null) {
            return;
        }
        if (fx != null) {
            fx.run();
        } else {
            HuntFx.impact(origin, spec.boundingRadius(), launch);
        }
        for (Player p : playersInZone(spec)) {
            applyMitigatedDamage(p, origin, damage, launch);
            if (launch && !braced(p)) {
                flashLegacyHud(p, "吹き飛ばされた");
            } else if (launch) {
                flashLegacyHud(p, "支えで打ち上げを受けた");
            } else if (!braced(p)) {
                Vector push = p.getLocation().toVector().subtract(origin.toVector()).setY(0);
                if (push.lengthSquared() > 1.0e-6) {
                    p.setVelocity(push.normalize().multiply(0.75).setY(0.30));
                }
            }
            if (extraEffect != null) {
                extraEffect.accept(p);
            }
        }
        detonateAddsInZone(spec);
    }

    private void detonateAddsInZone(HuntGroundAoE.ZoneSpec spec) {
        if (spec == null) {
            return;
        }
        pruneAdds();
        Iterator<UUID> it = addIds.iterator();
        while (it.hasNext()) {
            UUID id = it.next();
            Entity e = Bukkit.getEntity(id);
            if (!(e instanceof LivingEntity living) || living.isDead()) {
                it.remove();
                continue;
            }
            if (!spec.contains(living.getLocation())) {
                continue;
            }
            Location at = living.getLocation();
            HuntFx.addPop(at);
            LivingEntity source = bossOrNull();
            for (Player p : nearby(at, 4)) {
                HuntKitDamage.run(() -> p.damage(4.0, source));
                HuntDebug.line(
                        plugin,
                        "impact move=add-pop player=" + p.getName() + " raw=4.0 dealt=4.0 mod=none x=0 y=0 z=0");
                flashLegacyHud(p, "眷属が巻き込まれた");
            }
            living.remove();
            it.remove();
        }
    }

    /** すごいビームしたあとのこぶん 3.75s — beam then saw. */
    private void combo(LivingEntity boss) {
        int gen = moveGen;
        warnNear(boss, "ビームからのこ", "ビームを横に、あとのこを避けて");
        HuntFx.comboAnnounce(boss.getLocation());
        beam(boss, true);
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (!busy || moveGen != gen || !encounterLive.test(encounterId)) {
                                return;
                            }
                            LivingEntity living = bossOrNull();
                            if (living == null) {
                                releaseLock();
                                return;
                            }
                            Player focus = nearestPlayer(living);
                            if (focus != null) {
                                HuntAim.face(living, focus.getLocation());
                            }
                            slash(living, true);
                            unlockAfter(24L);
                        },
                        51L);
    }


    private void summonWave(LivingEntity boss) {
        pruneAdds();
        int cap = plugin.getConfig().getInt("hunt.max-adds", 12);
        if (addIds.size() >= cap) {
            return;
        }
        int n = Math.min(phase.waveSize(), cap - addIds.size());
        if (n <= 0) {
            return;
        }
        HuntCues.SUMMON.play(plugin, boss);
        Location base = boss.getLocation();
        boolean stealth = phase != HuntPhase.ONE;
        int stealthLeft = stealth ? Math.min(2, n) : 0;
        Location arenaCenter = arenaCenterOrNull();
        for (int i = 0; i < n; i++) {
            double ang = (Math.PI * 2 * i) / Math.max(1, n);
            double dist = 6.0 + (i % 3) * 2.5;
            Location raw = base.clone().add(Math.cos(ang) * dist, 0, Math.sin(ang) * dist);
            Location at = clampAddSpawn(arenaCenter, raw, arenaRadius, arenaHeight);
            boolean hide = stealthLeft > 0;
            if (hide) {
                stealthLeft--;
            }
            addIds.add(spawner.spawnAdd(at, 28.0, hide, kind).getUniqueId());
        }
        HuntFx.summon(base, n);
        warnNear(boss, "眷属ウェーブ", n + "体（薙ぎ／投網）");
    }

    private boolean sweepAdds(Player caster) {
        boolean hit = false;
        List<HuntTelegraph.Ring> rings = new ArrayList<>();
        rings.addAll(telegraph.of(HuntTelegraph.Kind.SLAM));
        rings.addAll(telegraph.of(HuntTelegraph.Kind.SWEEP));
        rings.addAll(telegraph.of(HuntTelegraph.Kind.THRUST));
        rings.addAll(telegraph.of(HuntTelegraph.Kind.LANDING));
        pruneAdds();
        for (HuntTelegraph.Ring ring : rings) {
            for (UUID id : new ArrayList<>(addIds)) {
                Entity e = Bukkit.getEntity(id);
                if (!(e instanceof LivingEntity living) || living.isDead()) {
                    continue;
                }
                if (!ring.contains(living.getLocation())) {
                    continue;
                }
                Vector away = living.getLocation().toVector().subtract(ring.origin().toVector()).setY(0);
                if (away.lengthSquared() < 1.0e-4) {
                    away = caster.getLocation().getDirection().setY(0);
                }
                if (away.lengthSquared() > 1.0e-4) {
                    living.setVelocity(away.normalize().multiply(1.55).setY(0.35));
                }
                hit = true;
            }
        }
        if (hit) {
            flashLegacyHud(caster, "支援+  薙ぎで円の中を払った");
        }
        return hit;
    }

    private boolean interruptBeam(Player caster) {
        int n = telegraph.cancel(HuntTelegraph.Kind.THRUST);
        if (n <= 0) {
            return false;
        }
        stanceBridge.endBeam();
        flashLegacyHud(caster, "支援+  急所で直線を崩した");
        HuntDebug.line(plugin, "cancel skill=miner kind=thrust count=" + n);
        warnNear(bossOrNull(), "ビーム崩れ", "突っ込み窓");
        moveGen++;
        releaseLock();
        return true;
    }

    private boolean interruptBlink(Player caster) {
        int n = telegraph.cancel(HuntTelegraph.Kind.LANDING);
        if (n <= 0) {
            return false;
        }
        flashLegacyHud(caster, "支援+  足元崩しで着地を崩した");
        HuntDebug.line(plugin, "cancel skill=digger kind=landing count=" + n);
        warnNear(bossOrNull(), "瞬移崩れ", "突っ込み窓");
        moveGen++;
        releaseLock();
        return true;
    }

    private boolean brace(Player caster) {
        long until = System.currentTimeMillis() + 8_000L;
        for (Player p : nearby(caster.getLocation(), 10)) {
            braceUntil.put(p.getUniqueId(), until);
        }
        braceUntil.put(caster.getUniqueId(), until);
        boolean danger = telegraph.has(HuntTelegraph.Kind.SLAM);
        if (danger) {
            flashLegacyHud(caster, "支援+  支え — 回転に備えた");
        }
        return danger;
    }

    private boolean plantHeal(Player caster) {
        healZones.add(new HealZone(caster.getLocation().clone(), System.currentTimeMillis() + 16_000L));
        boolean danger =
                telegraph.has(HuntTelegraph.Kind.SLAM) || telegraph.has(HuntTelegraph.Kind.THRUST);
        if (danger) {
            flashLegacyHud(caster, "支援+  再生の種 — ゾーンで踏みとどまれる");
        }
        return danger;
    }

    private boolean clumpAdds(Player caster) {
        pruneAdds();
        if (addIds.size() < 2) {
            return false;
        }
        Location dest = caster.getLocation();
        for (UUID id : addIds) {
            Entity e = Bukkit.getEntity(id);
            if (!(e instanceof LivingEntity living) || living.isDead()) {
                continue;
            }
            Vector pull = dest.toVector().subtract(living.getLocation().toVector()).setY(0);
            if (pull.lengthSquared() > 1.0e-4) {
                living.setVelocity(pull.normalize().multiply(1.15).setY(0.2));
            }
        }
        flashLegacyHud(caster, "支援+  投網で眷属を寄せた");
        return true;
    }

    private boolean reveal(Player caster) {
        boolean hit = false;
        pruneAdds();
        for (UUID id : addIds) {
            Entity e = Bukkit.getEntity(id);
            if (e instanceof LivingEntity living && living.getScoreboardTags().contains(HuntSpawner.STEALTH_TAG)) {
                living.removePotionEffect(PotionEffectType.INVISIBILITY);
                living.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 12 * 20, 0, false, true, true));
                living.removeScoreboardTag(HuntSpawner.STEALTH_TAG);
                living.customName(HuntSpawner.addDisplayName(kind, false));
                living.setCustomNameVisible(true);
                HuntSpawner.equipThemedAdd(living, kind);
                hit = true;
            }
        }
        if (hit) {
            flashLegacyHud(caster, "支援+  洞窟見え — 潜伏眷属を見た");
        }
        return hit;
    }

    private boolean bait(Player caster) {
        baitId = caster.getUniqueId();
        baitUntilMs = System.currentTimeMillis() + 8_000L;
        LivingEntity boss = bossOrNull();
        if (boss != null) {
            HuntAim.face(boss, caster.getLocation());
            if (boss instanceof Monster monster) {
                monster.setTarget(caster);
            }
        }
        flashLegacyHud(caster, "支援+  囮 — 視線を引いた");
        warnNear(boss, "囮", caster.getName() + " を見ている");
        return true;
    }

    private boolean cleanse(Player caster) {
        boolean hit = false;
        for (Player p : nearby(caster.getLocation(), 10)) {
            boolean had =
                    p.hasPotionEffect(PotionEffectType.SLOWNESS)
                            || p.hasPotionEffect(PotionEffectType.WEAKNESS)
                            || p.hasPotionEffect(PotionEffectType.MINING_FATIGUE)
                            || p.getFreezeTicks() > 0
                            || p.getFireTicks() > 0;
            p.removePotionEffect(PotionEffectType.SLOWNESS);
            p.removePotionEffect(PotionEffectType.WEAKNESS);
            p.removePotionEffect(PotionEffectType.MINING_FATIGUE);
            // グラキエス氷牢の氷殻も解除し、肩代わり/右クリック対象に残さない。
            prisonField.release(p.getUniqueId());
            p.setFreezeTicks(0);
            p.setFireTicks(0);
            if (had) {
                hit = true;
            }
        }
        if (hit) {
            flashLegacyHud(caster, "支援+  解毒 — 状態異常を消した");
        }
        return hit || telegraph.has(HuntTelegraph.Kind.THRUST);
    }

    private boolean smithWindow(Player caster) {
        if (!busy) {
            return false;
        }
        flashLegacyHud(caster, "支援+  砥ぎ — 隙に備え");
        return true;
    }

    private boolean personalSurvive(Player caster) {
        clutch.put(caster.getUniqueId(), 1);
        boolean ok =
                telegraph.has(HuntTelegraph.Kind.SLAM) || telegraph.has(HuntTelegraph.Kind.THRUST);
        if (ok) {
            flashLegacyHud(caster, "支援+  応急 — 次の1発");
        }
        return true;
    }

    private boolean enchanterCover(Player caster) {
        boolean ok =
                telegraph.has(HuntTelegraph.Kind.SLAM) || telegraph.has(HuntTelegraph.Kind.THRUST);
        if (ok) {
            flashLegacyHud(caster, "支援+  膜で被弾に備えた");
        }
        return ok;
    }

    private void enrage(LivingEntity boss) {
        if (enraged) {
            return;
        }
        enraged = true;
        HuntCues.ENRAGE.play(plugin, boss);
        HuntFx.enrage(boss);
        AttributeInstance speed = boss.getAttribute(Attribute.MOVEMENT_SPEED);
        if (speed != null) {
            speed.setBaseValue(Math.max(speed.getBaseValue(), 0.38));
        }
        AttributeInstance dmg = boss.getAttribute(Attribute.ATTACK_DAMAGE);
        if (dmg != null) {
            dmg.setBaseValue(dmg.getBaseValue() + 2.0);
        }
    }

    private boolean braced(Player player) {
        Long until = braceUntil.get(player.getUniqueId());
        return until != null && until > System.currentTimeMillis();
    }

    private boolean inHealZone(Location at) {
        long now = System.currentTimeMillis();
        healZones.removeIf(z -> z.untilMs < now);
        for (HealZone z : healZones) {
            if (z.origin.getWorld() == at.getWorld() && z.origin.distanceSquared(at) <= 36.0) {
                return true;
            }
        }
        return false;
    }

    private void pruneAdds() {
        addIds.removeIf(id -> Bukkit.getEntity(id) == null);
    }

    private void flashLegacyHud(Player p, String text) {
        if (HuntService.shouldShowLegacyHuntHud(kind)) {
            HuntHud.flash(p, text);
        }
    }

    private void warnNear(LivingEntity boss, String title, String sub) {
        if (!HuntService.shouldShowLegacyHuntHud(kind)) {
            return;
        }
        if (boss == null) {
            return;
        }
        Title shown =
                Title.title(
                        Component.text(title, NamedTextColor.RED),
                        Component.text(sub, NamedTextColor.GOLD),
                        Title.Times.times(
                                java.time.Duration.ofMillis(50),
                                java.time.Duration.ofMillis(1600),
                                java.time.Duration.ofMillis(200)));
        for (Player p : nearby(boss.getLocation(), WARN_RANGE)) {
            p.showTitle(shown);
        }
    }

    private static Vector flatDir(Location origin) {
        Vector dir = origin.getDirection().setY(0);
        if (dir.lengthSquared() < 1.0e-4) {
            dir = new Vector(0, 0, 1);
        }
        return dir.normalize();
    }

    private static List<Player> nearby(Location origin, double radius) {
        List<Player> out = new ArrayList<>();
        if (origin.getWorld() == null) {
            return out;
        }
        double r2 = radius * radius;
        for (Player p : origin.getWorld().getPlayers()) {
            if (!p.isDead() && HuntService.guarded(p) && p.getLocation().distanceSquared(origin) <= r2) {
                out.add(p);
            }
        }
        return out;
    }

    private Player nearestPlayer(LivingEntity boss) {
        if (System.currentTimeMillis() < baitUntilMs && baitId != null) {
            Player bait = Bukkit.getPlayer(baitId);
            if (bait != null && bait.isOnline()) {
                for (Player p : nearby(boss.getLocation(), WARN_RANGE)) {
                    if (p.getUniqueId().equals(baitId)) {
                        return bait;
                    }
                }
            }
        }
        Player best = null;
        double bestDist = Double.POSITIVE_INFINITY;
        for (Player p : nearby(boss.getLocation(), WARN_RANGE)) {
            double d = HuntAim.horizontalDist(boss.getLocation(), p.getLocation());
            if (d < bestDist) {
                bestDist = d;
                best = p;
            }
        }
        return best;
    }

    private void logStart(LivingEntity boss, String move, Player focus, boolean blink) {
        Location at = boss.getLocation();
        double tx = 0;
        double ty = 0;
        double tz = 0;
        double landx = 0;
        double landy = 0;
        double landz = 0;
        if (focus != null) {
            Location focusAt = focus.getLocation();
            tx = focusAt.getX();
            ty = focusAt.getY();
            tz = focusAt.getZ();
            if (blink) {
                Location land = HuntAim.landing(at, focusAt);
                landx = land.getX();
                landy = land.getY();
                landz = land.getZ();
            }
        }
        String target = focus == null ? "-" : focus.getName();
        HuntDebug.line(
                plugin,
                String.format(
                        Locale.ROOT,
                        "start kit=%s move=%s target=%s x=%.2f y=%.2f z=%.2f yaw=%.1f tx=%.2f ty=%.2f tz=%.2f blink=%s ai=%s landx=%.2f landy=%.2f landz=%.2f",
                        kind.id(),
                        move,
                        target,
                        at.getX(),
                        at.getY(),
                        at.getZ(),
                        at.getYaw(),
                        tx,
                        ty,
                        tz,
                        blink,
                        boss.hasAI(),
                        landx,
                        landy,
                        landz));
        HuntDebug.line(
                plugin,
                String.format(Locale.ROOT, "ai kit=%s move=%s enabled=%s", kind.id(), move, boss.hasAI()));
    }

    private void logImpact(Player player, Location origin, double raw, double dealt) {
        String move = casting.isEmpty() ? "unknown" : casting;
        HuntDebug.line(
                plugin,
                String.format(
                        Locale.ROOT,
                        "impact move=%s player=%s raw=%.4f dealt=%.4f mod=%s x=%.2f y=%.2f z=%.2f",
                        move,
                        player.getName(),
                        raw,
                        dealt,
                        impactMod(raw, dealt, player),
                        origin.getX(),
                        origin.getY(),
                        origin.getZ()));
    }

    /** Label only. Does not touch heal zones (those mutate when scanned). */
    private String impactMod(double raw, double dealt, Player player) {
        if (raw == 0.0d) {
            return "none";
        }
        double ratio = dealt / raw;
        if (Math.abs(ratio - 0.35d) < 0.02d) {
            return "clutch";
        }
        if (Math.abs(ratio - 0.55d) < 0.02d) {
            return braced(player) ? "brace" : "heal";
        }
        return "none";
    }

    private LivingEntity bossOrNull() {
        if (Bukkit.getEntity(bossId) instanceof LivingEntity living
                && living.isValid()
                && !living.isDead()) {
            return living;
        }
        return null;
    }

    // =========================================================================
    // Batch B-209: 灰燼の覇王・アシュヴァルド (Ashvald) 2-Phase Souls-like Combat
    // =========================================================================

    private void tickAshvald(LivingEntity boss, long nowMs) {
        ashvaldStanceTracker.tick(nowMs);
        double hpRatio =
                virtualHealth != null
                        ? virtualHealth.ratio()
                        : boss.getHealth() / Math.max(1.0d, boss.getMaxHealth());
        if (!ashvaldPhase2Triggered && hpRatio <= HuntAshvaldMove.PHASE2_THRESHOLD) {
            ashvaldPhase2Triggered = true;
            ashvaldPhase = 2;
            phase = HuntPhase.TWO;
            ashvaldStanceTracker.onPhaseChange(2);
            startAshvaldPhase2Ignite(boss);
            return;
        }
        if (!busy && nowMs >= recoverUntilMs) {
            startAshvald(boss, HuntAshvaldMove.pick(ashvaldPhase));
        }
    }

    /**
     * OP専用デバッグ: Ashvald の指定技を即座に強制発動する（{@code /hunt force-move} から呼ばれる）。
     * 進行中の予告をキャンセルし、第2形態技なら形態も引き上げる。
     *
     * @return 強制発動できた場合のみ true
     */
    public boolean forceAshvaldMove(LivingEntity boss, HuntAshvaldMove move) {
        if (kind != HuntKitKind.ASHVALD || boss == null || closed || move == null) {
            return false;
        }
        telegraph.cancelAll();
        ashvaldInvulnerable = false;
        ashvaldPhase = Math.max(ashvaldPhase, move.minPhase());
        startAshvald(boss, move);
        return true;
    }

    public void enterDefeatState(
            LivingEntity boss, HuntVirtualHealthPool pool, Collection<UUID> participants) {
        if (boss == null) {
            return;
        }
        ashvaldInvulnerable = true;
        BossStanceRegistry.remove(bossId);
        ashvaldSubtitle = "灰燼に帰す……";
        int baseFlags = ashvaldPhase >= 2 ? AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED : 0;
        setAshvaldMotion(
                AshvaldCompanionBridge.MOTION_DEFEAT,
                (int) (kind.defeatTicks() * 50L),
                boss.getLocation(),
                0.35f,
                baseFlags);
        World w = boss.getWorld();
        if (w != null) {
            Location loc = boss.getLocation();
            w.playSound(loc, Sound.ENTITY_WITHER_DEATH, 1.4f, 0.65f);
        }
        syncCompanionState(boss, true, pool, participants, true);
    }

    public void syncCompanionState(
            LivingEntity boss,
            boolean dying,
            HuntVirtualHealthPool pool,
            Collection<UUID> participants,
            boolean bumpSeq) {
        if (companionBridge == null || boss == null || !boss.isValid()) {
            return;
        }
        long now = System.currentTimeMillis();
        Location loc = boss.getLocation();
        Vector vel = boss.getVelocity();
        float speed = (float) Math.hypot(vel.getX(), vel.getZ());

        byte motion = ashvaldMotionId;
        int durationMs = ashvaldMotionDurationMs;
        int elapsedMs = (int) Math.max(0L, now - ashvaldMotionStartedMs);
        int flags = ashvaldFlags;
        if (ashvaldPhase >= 2 && ashvaldMotionId != AshvaldCompanionBridge.MOTION_PHASE2_IGNITE) {
            flags |= AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED;
        }
        boolean staggeredNow = ashvaldStanceTracker.isStaggered(now);
        if (staggeredNow) {
            flags |= AshvaldCompanionBridge.FLAG_STANCE_BROKEN;
        } else {
            flags &= ~AshvaldCompanionBridge.FLAG_STANCE_BROKEN;
        }
        if (dying) {
            motion = AshvaldCompanionBridge.MOTION_DEFEAT;
            durationMs = (int) (kind.defeatTicks() * 50L);
        } else if (!busy) {
            if (speed > 0.02f) {
                motion = AshvaldCompanionBridge.MOTION_WALK_DRAG;
                flags |= AshvaldCompanionBridge.FLAG_WEAPON_DRAGGING;
            } else {
                motion = AshvaldCompanionBridge.MOTION_IDLE;
            }
            ashvaldSubtitle = defaultAshvaldSubtitle();
            durationMs = 1000;
            elapsedMs = (int) (now % 1000L);
            ashvaldCameraShake = Math.max(0.0f, ashvaldCameraShake - 0.12f);
        } else if (durationMs > 0 && elapsedMs > durationMs) {
            elapsedMs = durationMs;
        }

        double currentHp = pool != null ? pool.currentHealth() : boss.getHealth();
        double maxHp = pool != null ? pool.maxHealth() : Math.max(1.0d, boss.getMaxHealth());
        int eventSeq = bumpSeq ? companionBridge.nextEventSeq() : companionBridge.currentEventSeq();
        AshvaldCompanionBridge.StatePayload payload =
                new AshvaldCompanionBridge.StatePayload(
                        boss.getUniqueId(),
                        kind.id(),
                        kind.displayName(),
                        ashvaldSubtitle,
                        loc.getX(),
                        loc.getY(),
                        loc.getZ(),
                        loc.getYaw(),
                        speed,
                        currentHp,
                        maxHp,
                        (byte) ashvaldPhase,
                        motion,
                        elapsedMs,
                        durationMs,
                        ashvaldTargetX,
                        ashvaldTargetY,
                        ashvaldTargetZ,
                        ashvaldCameraShake,
                        (byte) (flags & 0xFF),
                        eventSeq);
        float maxStance = (float) ashvaldStanceTracker.maxStance();
        float stanceBuildup =
                staggeredNow
                        ? maxStance
                        : (float) Math.max(0.0d, ashvaldStanceTracker.maxStance() - ashvaldStanceTracker.currentStance());
        companionBridge.broadcastState(
                loc,
                participants,
                payload,
                stanceBuildup,
                maxStance);
        ashvaldFlags &=
                ~(AshvaldCompanionBridge.FLAG_SLASH_BURST
                        | AshvaldCompanionBridge.FLAG_PARRY_FLASH
                        | AshvaldCompanionBridge.FLAG_HIT_FLINCH);
        telegraph.syncZones();
    }

    private void setAshvaldMotion(
            byte motionId, int durationMs, Location target, float cameraShake, int flags) {
        this.ashvaldMotionId = motionId;
        this.ashvaldMotionStartedMs = System.currentTimeMillis();
        this.ashvaldMotionDurationMs = Math.max(0, durationMs);
        if (target != null) {
            this.ashvaldTargetX = target.getX();
            this.ashvaldTargetY = target.getY();
            this.ashvaldTargetZ = target.getZ();
        }
        this.ashvaldCameraShake = Math.max(0.0f, Math.min(1.0f, cameraShake));
        this.ashvaldFlags = flags;
    }

    private String defaultAshvaldSubtitle() {
        return ashvaldPhase >= 2 ? DEFAULT_ASHVALD_SUBTITLE_P2 : DEFAULT_ASHVALD_SUBTITLE_P1;
    }

    private void pushAshvaldStateNow(LivingEntity boss) {
        syncCompanionState(boss, false, virtualHealth, participantsSupplier.get(), true);
    }

    private void warnAshvaldActionBar(LivingEntity boss, String text) {
        if (boss == null || text == null || text.isBlank()) {
            return;
        }
        this.ashvaldSubtitle = text;
        pushAshvaldStateNow(boss);
    }

    // ---- Ashvald stance / parry (B-209 V3) ----

    /**
     * Just-dodge parry against Ashvald: applies fixed stance damage, flashes
     * the parry flag for one packet and breaks stance when it reaches 0.
     * Ignored while Ashvald is invulnerable, staggered or dead.
     */
    public void onPlayerJustDodgedAshvald(Player player) {
        if (kind != HuntKitKind.ASHVALD || player == null || closed) {
            return;
        }
        LivingEntity boss = bossOrNull();
        if (boss == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (ashvaldInvulnerable || ashvaldStanceTracker.isStaggered(now)) {
            return;
        }
        boolean broken = ashvaldStanceTracker.applyJustDodgeParry(now);
        if (broken) {
            // publishStanceView の残り時間計算より前に崩し開始時刻を記録する。
            ashvaldStaggerStartedWallMs = now;
        }
        ashvaldFlags |= AshvaldCompanionBridge.FLAG_PARRY_FLASH;
        ashvaldCameraShake = 0.55f;
        World w = boss.getWorld();
        if (w != null) {
            Location at = boss.getLocation();
            w.playSound(at, Sound.BLOCK_ANVIL_PLACE, 1.2f, 1.85f);
            w.playSound(at, Sound.ITEM_SHIELD_BLOCK, 1.2f, 1.5f);
            w.playSound(at, Sound.ENTITY_PLAYER_ATTACK_CRIT, 1.2f, 1.0f);
        }
        pushAshvaldStateNow(boss);
        publishStanceView();
        if (broken) {
            triggerAshvaldStaggerBreak(boss, player);
        }
    }

    /**
     * Normal hit on Ashvald: one-packet hit-flinch flag plus scaled stance
     * damage (5..12). Breaks stance when it reaches 0.
     *
     * @return true when this hit newly triggered the stagger break
     */
    public boolean onAshvaldDamaged(Player attacker, double rawDamage) {
        if (kind != HuntKitKind.ASHVALD || attacker == null || closed) {
            return false;
        }
        LivingEntity boss = bossOrNull();
        if (boss == null || ashvaldInvulnerable) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (ashvaldStanceTracker.isStaggered(now)) {
            return false;
        }
        boolean broken = ashvaldStanceTracker.applyHitDamage(rawDamage, now);
        if (broken) {
            ashvaldStaggerStartedWallMs = now;
        }
        ashvaldFlags |= AshvaldCompanionBridge.FLAG_HIT_FLINCH;
        pushAshvaldStateNow(boss);
        publishStanceView();
        if (broken) {
            triggerAshvaldStaggerBreak(boss, attacker);
        }
        return broken;
    }

    /**
     * Stance break: cancels the current move, kneels Ashvald for 3 seconds
     * (incoming damage x1.5 via {@link #incomingMultiplier()}), then releases.
     */
    public void triggerAshvaldStaggerBreak(LivingEntity boss, Player breaker) {
        if (boss == null || kind != HuntKitKind.ASHVALD) {
            return;
        }
        telegraph.cancelAll();
        ashvaldStaggerStartedWallMs = System.currentTimeMillis();
        int gen = ++moveGen;
        busy = true;
        casting = "ashvald_stagger_break";
        // If broken mid-air (e.g. SKY_METEOR_SLAM), snap safely to arena ground before freezing.
        if ((ashvaldFlags & AshvaldCompanionBridge.FLAG_AIRBORNE) != 0) {
            Location ground = clampBlinkLanding(arenaCenterOrNull(), boss.getLocation(), arenaRadius, arenaHeight);
            ground.setYaw(boss.getLocation().getYaw());
            ground.setPitch(0f);
            boss.teleport(ground);
        }
        ashvaldFlags &= ~AshvaldCompanionBridge.FLAG_AIRBORNE;
        freezeCast(boss, true);
        int baseFlags = ashvaldPhase >= 2 ? AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED : 0;
        setAshvaldMotion(
                AshvaldCompanionBridge.MOTION_STAGGER_KNEEL,
                (int) AshvaldStanceTracker.STAGGER_DURATION_MS,
                boss.getLocation(),
                0.75f,
                baseFlags | AshvaldCompanionBridge.FLAG_STANCE_BROKEN);
        String text = "⚡ 体勢崩し！ 3秒間 致命の好機（与ダメ1.5倍）！";
        ashvaldSubtitle = text;
        if (breaker != null) {
            ActionBarOutbox.show("FuguRpg", breaker, Component.text(text, NamedTextColor.GOLD));
        }
        World w = boss.getWorld();
        if (w != null) {
            Location at = boss.getLocation();
            w.playSound(at, Sound.ENTITY_GENERIC_EXPLODE, 1.4f, 0.6f);
            w.playSound(at, Sound.BLOCK_ANVIL_LAND, 1.5f, 0.7f);
            w.playSound(at, Sound.ENTITY_WITHER_BREAK_BLOCK, 1.2f, 0.8f);
        }
        pushAshvaldStateNow(boss);
        publishStanceView();
        unlockAfter(60L, gen);
    }

    static float normalizeYaw(float yaw) {
        double y = yaw % 360.0d;
        if (y <= -180.0d) {
            y += 360.0d;
        } else if (y > 180.0d) {
            y -= 360.0d;
        }
        return (float) y;
    }

    /** Turns {@code currentYaw} toward {@code targetYaw} by at most {@code maxDeltaDeg}. */
    static float turnTowardYaw(float currentYaw, float targetYaw, float maxDeltaDeg) {
        float delta = normalizeYaw(targetYaw - currentYaw);
        float clamped = Math.max(-maxDeltaDeg, Math.min(maxDeltaDeg, delta));
        return normalizeYaw(currentYaw + clamped);
    }

    /** Rotates Ashvald toward the nearest player by at most 14 degrees and syncs state. */
    private void rotateAshvaldTowardNearestPlayer(LivingEntity boss) {
        if (boss == null) {
            return;
        }
        Player nearest = nearestPlayer(boss);
        if (nearest == null) {
            return;
        }
        Vector to = nearest.getLocation().toVector().subtract(boss.getLocation().toVector()).setY(0);
        if (to.lengthSquared() < 1.0e-6) {
            return;
        }
        Location aimed = boss.getLocation().clone().setDirection(to);
        float turned = turnTowardYaw(boss.getLocation().getYaw(), aimed.getYaw(), 14.0f);
        boss.setRotation(turned, 0f);
        ashvaldTargetX = nearest.getLocation().getX();
        ashvaldTargetY = nearest.getLocation().getY();
        ashvaldTargetZ = nearest.getLocation().getZ();
        pushAshvaldStateNow(boss);
    }

    /**
     * Schedules capped tracking turns every 2 ticks strictly before
     * {@code lockDelayTicks}; the caller locks the axis (and creates the zone
     * spec) at the lock tick, 7 ticks before impact.
     */
    private void scheduleAshvaldTracking(int gen, long lockDelayTicks) {
        for (long delay = 2L; delay < lockDelayTicks; delay += 2L) {
            final long at = delay;
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                    return;
                                }
                                LivingEntity live = bossOrNull();
                                if (live != null) {
                                    rotateAshvaldTowardNearestPlayer(live);
                                }
                            },
                            at);
        }
    }

    private void startAshvaldPhase2Ignite(LivingEntity boss) {
        telegraph.cancelAll();
        int gen = ++moveGen;
        busy = true;
        ashvaldInvulnerable = true;
        casting = "phase2_ignite";
        freezeCast(boss, true);
        Location origin = boss.getLocation().clone();
        setAshvaldMotion(
                AshvaldCompanionBridge.MOTION_PHASE2_IGNITE,
                2600,
                origin,
                0.55f,
                0);

        Bukkit.broadcast(
                Component.text(
                        "[Hunt] 灰燼の覇王・アシュヴァルドが溶鉄覚醒（第2形態）へ移行！",
                        NamedTextColor.GOLD));
        warnAshvaldActionBar(boss, "⚠ 溶鉄覚醒 — 2.6秒後に全方位衝撃波！");
        World world = origin.getWorld();
        if (world != null) {
            world.playSound(origin, Sound.ENTITY_WITHER_SPAWN, 1.2f, 0.7f);
        }

        // 1.0s (20t): molten blade ignites from hilt to tip
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                return;
                            }
                            LivingEntity live = bossOrNull();
                            if (live == null) {
                                return;
                            }
                            ashvaldFlags |= AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED;
                            ashvaldCameraShake = 0.70f;
                            pushAshvaldStateNow(live);
                            World w = live.getWorld();
                            if (w != null) {
                                Location at = live.getLocation();
                                w.playSound(at, Sound.ITEM_FIRECHARGE_USE, 1.5f, 0.55f);
                            }
                        },
                        20L);

        // 2.6s (52t): full 360 knockback shockwave & release invulnerability
        HuntGroundAoE.ZoneSpec spec = HuntGroundAoE.ZoneSpec.circle(origin, 11.0d);
        telegraph.startZone(
                spec,
                52,
                Particle.LAVA,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> {
                    if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                        return;
                    }
                    ashvaldInvulnerable = false;
                    ashvaldSubtitle = defaultAshvaldSubtitle();
                    ashvaldFlags = AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                    ashvaldCameraShake = 0.95f;
                    LivingEntity live = bossOrNull();
                    if (live != null) {
                        pushAshvaldStateNow(live);
                    }
                    zoneImpact(
                            spec,
                            9.5d,
                            true,
                            () -> {
                                HuntFx.ashvaldShockwaveImpact(plugin, origin, 11.0d, ashvaldPhase >= 2);
                                World w = origin.getWorld();
                                if (w != null) {
                                    w.playSound(origin, Sound.ENTITY_GENERIC_EXPLODE, 1.6f, 0.6f);
                                }
                            },
                            p -> p.setFireTicks(Math.max(p.getFireTicks(), 60)));
                });
        unlockAfter(56L, gen);
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (moveGen == gen) {
                                ashvaldInvulnerable = false;
                            }
                        },
                        58L);
    }

    private void startAshvald(LivingEntity boss, HuntAshvaldMove move) {
        busy = true;
        freezeCast(boss, true);
        casting = move.name().toLowerCase(Locale.ROOT);
        int gen = ++moveGen;
        Player focus = nearestPlayer(boss);
        if (focus != null) {
            HuntAim.face(boss, focus.getLocation());
        }
        long failsafe = move.clipTicks() + 30L;
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (busy && moveGen == gen) {
                                ashvaldInvulnerable = false;
                                releaseLock();
                            }
                        },
                        failsafe);
        logStart(boss, casting, focus, false);
        switch (move) {
            case DELAYED_CLEAVE -> ashvaldDelayedCleave(boss, focus, gen);
            case DRAG_LUNGE -> ashvaldDragLunge(boss, focus, gen);
            case FEINT_COUNTER -> ashvaldFeintCounter(boss, focus, gen);
            case DELAYED_ASH_PILLARS -> ashvaldDelayedAshPillars(boss, focus, gen);
            case SKY_METEOR_SLAM -> ashvaldSkyMeteorSlam(boss, focus, gen);
            case MOLTEN_JUDGMENT -> ashvaldMoltenJudgment(boss, focus, gen);
            case ASH_VERTICAL_CLEAVE -> ashvaldVerticalCleave(boss, focus, gen);
            case STOMP_THRUST -> ashvaldStompThrust(boss, focus, gen);
            case INFERNO_WHIRLWIND -> ashvaldInfernoWhirlwind(boss, focus, gen);
            case CROSS_REND -> ashvaldCrossRend(boss, focus, gen);
        }
    }

    /** 灰燼の大振り・ディレイ二連: 1.15s溜め→0.14s 220°薙ぎ払い8.5m→0.55s後逆袈裟追撃 */
    private void ashvaldDelayedCleave(LivingEntity boss, Player focus, int gen) {
        Location origin = boss.getLocation().clone();
        Vector dir = flatDir(origin);
        Location target = focus != null ? focus.getLocation() : origin.clone().add(dir.clone().multiply(6.0));
        int baseFlags = ashvaldPhase >= 2 ? AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED : 0;
        setAshvaldMotion(
                AshvaldCompanionBridge.MOTION_DELAYED_CLEAVE,
                HuntAshvaldMove.DELAYED_CLEAVE.durationMs(),
                target,
                0.20f,
                baseFlags);
        pushAshvaldStateNow(boss);
        warnAshvaldActionBar(boss, "⚠ 灰燼の大振り — 溜め→220°二連薙ぎ");
        World w = origin.getWorld();
        if (w != null) {
            w.playSound(origin, Sound.ITEM_TRIDENT_THUNDER, 0.9f, 0.55f);
        }

        // Tracking windup: rotate toward the nearest player (max 14deg/2t)
        // during the first half, then lock the axis 7t before the tick-23 impact.
        // Impact timing, range and damage are unchanged; only the floor telegraph
        // is created at lock time so its direction matches the locked axis.
        scheduleAshvaldTracking(gen, 16L);
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                return;
                            }
                            LivingEntity live = bossOrNull();
                            if (live == null) {
                                return;
                            }
                            rotateAshvaldTowardNearestPlayer(live);
                            Location lockedOrigin = live.getLocation().clone();
                            Vector lockedDir = flatDir(lockedOrigin);
                            HuntGroundAoE.ZoneSpec firstSpec =
                                    HuntGroundAoE.ZoneSpec.cone(lockedOrigin, lockedDir.getX(), lockedDir.getZ(), 8.5d, 110.0d);
                            telegraph.startZone(
                                    firstSpec,
                                    7,
                                    Particle.FLAME,
                                    HuntTelegraph.Kind.SWEEP,
                                    true,
                                    () -> {
                                        if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                            return;
                                        }
                                        ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                                        ashvaldCameraShake = 0.60f;
                                        LivingEntity hitLive = bossOrNull();
                                        if (hitLive != null) {
                                            pushAshvaldStateNow(hitLive);
                                        }
                                        zoneImpact(
                                                firstSpec,
                                                9.0d,
                                                false,
                                                () -> {
                                                    HuntFx.ashvaldSlashImpact(plugin, lockedOrigin, lockedDir, 8.5d, 110.0d, ashvaldPhase >= 2);
                                                    World world = lockedOrigin.getWorld();
                                                    if (world != null) {
                                                        world.playSound(lockedOrigin, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.6f, 0.55f);
                                                    }
                                                },
                                                null);
                                    });
                        },
                        16L);

        // 0.55s (11t) after first swing (tick 34): reverse diagonal follow-up
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                return;
                            }
                            LivingEntity live = bossOrNull();
                            if (live == null) {
                                return;
                            }
                            Player reFocus = nearestPlayer(live);
                            if (reFocus != null) {
                                HuntAim.face(live, reFocus.getLocation());
                            }
                            warnAshvaldActionBar(live, "⚠ 逆袈裟追撃！背後に回り込め！");
                            // Follow-up windup (11t): one capped tracking turn at
                            // +2t, axis locked at +4t (7t before the tick-34 impact).
                            scheduleAshvaldTracking(gen, 4L);
                            plugin.getServer()
                                    .getScheduler()
                                    .runTaskLater(
                                            plugin,
                                            () -> {
                                                if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                                    return;
                                                }
                                                LivingEntity lockedLive = bossOrNull();
                                                if (lockedLive == null) {
                                                    return;
                                                }
                                                rotateAshvaldTowardNearestPlayer(lockedLive);
                                                Location origin2 = lockedLive.getLocation().clone();
                                                Vector dir2 = flatDir(origin2);
                                                HuntGroundAoE.ZoneSpec secondSpec =
                                                        HuntGroundAoE.ZoneSpec.cone(origin2, dir2.getX(), dir2.getZ(), 8.5d, 110.0d);
                                                telegraph.startZone(
                                                        secondSpec,
                                                        7,
                                                        Particle.FLAME,
                                                        HuntTelegraph.Kind.SWEEP,
                                                        true,
                                                        () -> {
                                                            ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                                                            ashvaldCameraShake = 0.65f;
                                                            pushAshvaldStateNow(lockedLive);
                                                            zoneImpact(
                                                                    secondSpec,
                                                                    8.5d,
                                                                    false,
                                                                    () -> {
                                                                        HuntFx.ashvaldSlashImpact(plugin, origin2, dir2, 8.5d, 110.0d, ashvaldPhase >= 2);
                                                                        World world = origin2.getWorld();
                                                                        if (world != null) {
                                                                            world.playSound(origin2, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.6f, 0.7f);
                                                                        }
                                                                    },
                                                                    null);
                                                        });
                                            },
                                            4L);
                        },
                        23L);
        unlockAfter(HuntAshvaldMove.DELAYED_CLEAVE.clipTicks(), gen);
    }

    /** 地引き突進・火花斬り上げ: 直線14m赤AoE突進→終点6m打ち上げ */
    private void ashvaldDragLunge(LivingEntity boss, Player focus, int gen) {
        Location origin = boss.getLocation().clone();
        Vector dir = flatDir(origin);
        Location rawEnd = origin.clone().add(dir.clone().multiply(14.0d));
        Location endLoc = clampBlinkLanding(arenaCenterOrNull(), rawEnd, arenaRadius, arenaHeight);
        int baseFlags = (ashvaldPhase >= 2 ? AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED : 0)
                | AshvaldCompanionBridge.FLAG_WEAPON_DRAGGING;
        setAshvaldMotion(
                AshvaldCompanionBridge.MOTION_DRAG_LUNGE,
                HuntAshvaldMove.DRAG_LUNGE.durationMs(),
                endLoc,
                0.35f,
                baseFlags);
        pushAshvaldStateNow(boss);
        warnAshvaldActionBar(boss, "⚠ 地引き突進 — 直線14m突進→終点打ち上げ");
        World w = origin.getWorld();
        if (w != null) {
            w.playSound(origin, Sound.BLOCK_GRINDSTONE_USE, 1.4f, 0.55f);
        }

        // Real locomotion over the 18t telegraph: ease-in (accelerating) slide
        // from origin to endLoc, clamped to the arena every tick, travel yaw
        // kept, weapon-dragging flag on, state synced every 2 ticks. The
        // tick-18 impact no longer warps the boss; the final step lands it.
        Location moveOrigin = origin.clone();
        Location moveEnd = endLoc.clone();
        float moveYaw = origin.getYaw();
        java.util.concurrent.atomic.AtomicBoolean lungeBlocked = new java.util.concurrent.atomic.AtomicBoolean(false);
        for (int step = 1; step <= 18; step++) {
            final int s = step;
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (closed || moveGen != gen || lungeBlocked.get() || !encounterLive.test(encounterId)) {
                                    return;
                                }
                                LivingEntity live = bossOrNull();
                                if (live == null) {
                                    return;
                                }
                                double t = s / 18.0d;
                                double eased = t * t;
                                Location interp =
                                        new Location(
                                                moveOrigin.getWorld(),
                                                moveOrigin.getX() + (moveEnd.getX() - moveOrigin.getX()) * eased,
                                                moveOrigin.getY() + (moveEnd.getY() - moveOrigin.getY()) * eased,
                                                moveOrigin.getZ() + (moveEnd.getZ() - moveOrigin.getZ()) * eased,
                                                moveYaw,
                                                0f);
                                Location safe =
                                        clampBlinkLanding(arenaCenterOrNull(), interp, arenaRadius, arenaHeight);
                                if (safe.getWorld() != null
                                        && (!safe.getBlock().isPassable()
                                                || !safe.clone().add(0.0d, 1.0d, 0.0d).getBlock().isPassable())) {
                                    lungeBlocked.set(true);
                                    return;
                                }
                                safe.setYaw(moveYaw);
                                safe.setPitch(0f);
                                live.teleport(safe);
                                ashvaldFlags |= AshvaldCompanionBridge.FLAG_WEAPON_DRAGGING;
                                if (s % 2 == 0) {
                                    pushAshvaldStateNow(live);
                                }
                            },
                            (long) s);
        }

        HuntGroundAoE.ZoneSpec lineSpec =
                HuntGroundAoE.ZoneSpec.line(origin, dir.getX(), dir.getZ(), 14.0d, 2.4d);
        telegraph.startZone(
                lineSpec,
                18,
                Particle.FLAME,
                HuntTelegraph.Kind.THRUST,
                true,
                () -> {
                    if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                        return;
                    }
                    LivingEntity live = bossOrNull();
                    if (live != null) {
                        // Tick-18 easing step above has already placed the boss at endLoc.
                        ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                        ashvaldCameraShake = 0.65f;
                        pushAshvaldStateNow(live);
                    }
                    zoneImpact(
                            lineSpec,
                            8.5d,
                            false,
                            () -> {
                                World world = origin.getWorld();
                                if (world != null) {
                                    world.playSound(endLoc, Sound.ENTITY_RAVAGER_ROAR, 1.1f, 0.7f);
                                }
                            },
                            null);

                    HuntGroundAoE.ZoneSpec uppercutSpec = HuntGroundAoE.ZoneSpec.circle(endLoc, 6.0d);
                    telegraph.startZone(
                            uppercutSpec,
                            10,
                            Particle.CRIT,
                            HuntTelegraph.Kind.SLAM,
                            true,
                            () -> {
                                if (live != null) {
                                    ashvaldCameraShake = 0.75f;
                                    pushAshvaldStateNow(live);
                                }
                                zoneImpact(
                                        uppercutSpec,
                                        9.5d,
                                        true,
                                        () -> HuntFx.ashvaldShockwaveImpact(plugin, endLoc, 6.0d, ashvaldPhase >= 2),
                                        null);
                            });
                });
        unlockAfter(HuntAshvaldMove.DRAG_LUNGE.clipTicks(), gen);
    }

    /** 【初見殺し①】偽装硬直・逆襲薙ぎ: 片膝1.1s→金属音＋白閃光→360° 9m回転斬り */
    private void ashvaldFeintCounter(LivingEntity boss, Player focus, int gen) {
        Location origin = boss.getLocation().clone();
        int baseFlags = ashvaldPhase >= 2 ? AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED : 0;
        // Bait players with staggerWindow flag during the feint knee-drop
        setAshvaldMotion(
                AshvaldCompanionBridge.MOTION_FEINT_COUNTER,
                HuntAshvaldMove.FEINT_COUNTER.durationMs(),
                origin,
                0.10f,
                baseFlags | AshvaldCompanionBridge.FLAG_STAGGER_WINDOW);
        pushAshvaldStateNow(boss);
        warnAshvaldActionBar(boss, "⚠ 偽装硬直 — 閃光直後に360°逆襲薙ぎ！");

        // 0.8s (16t): sharp metallic clang + white flash warning
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                return;
                            }
                            LivingEntity live = bossOrNull();
                            if (live == null) {
                                return;
                            }
                            Location at = live.getLocation();
                            ashvaldFlags = baseFlags;
                            ashvaldCameraShake = 0.45f;
                            pushAshvaldStateNow(live);
                            warnAshvaldActionBar(live, "⚡ キィンッ！9m外へ退避しろ！");
                            World w = at.getWorld();
                            if (w != null) {
                                w.playSound(at, Sound.BLOCK_ANVIL_LAND, 1.5f, 1.85f);
                                w.playSound(at, Sound.ENTITY_IRON_GOLEM_REPAIR, 1.3f, 1.6f);
                            }
                        },
                        16L);

        // 1.1s (22t): 360° 9.0m counter spin slash
        HuntGroundAoE.ZoneSpec spec = HuntGroundAoE.ZoneSpec.circle(origin, 9.0d);
        telegraph.startZone(
                spec,
                22,
                Particle.END_ROD,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> {
                    LivingEntity live = bossOrNull();
                    if (live != null) {
                        ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                        ashvaldCameraShake = 0.80f;
                        pushAshvaldStateNow(live);
                    }
                    zoneImpact(
                            spec,
                            11.0d,
                            true,
                            () -> {
                                HuntFx.ashvaldShockwaveImpact(plugin, origin, 9.0d, ashvaldPhase >= 2);
                                World w = origin.getWorld();
                                if (w != null) {
                                    w.playSound(origin, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.8f, 0.5f);
                                }
                            },
                            null);
                });
        unlockAfter(HuntAshvaldMove.FEINT_COUNTER.clipTicks(), gen);
    }

    /** 【初見殺し②】灰の落雷・二段時間差: 3連続赤円AoE→1.4s後に同一座標で二次爆発 */
    private void ashvaldDelayedAshPillars(LivingEntity boss, Player focus, int gen) {
        Location bossLoc = boss.getLocation().clone();
        int baseFlags = ashvaldPhase >= 2 ? AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED : 0;
        Location initialTarget = focus != null ? focus.getLocation().clone() : bossLoc.clone();
        setAshvaldMotion(
                AshvaldCompanionBridge.MOTION_DELAYED_ASH_PILLARS,
                HuntAshvaldMove.DELAYED_ASH_PILLARS.durationMs(),
                initialTarget,
                0.35f,
                baseFlags);
        pushAshvaldStateNow(boss);
        warnAshvaldActionBar(boss, "⚠ 灰の落雷 — 1.4秒後に二次爆発！");

        for (int i = 0; i < 3; i++) {
            final int pillarIdx = i;
            long spawnDelay = i * 8L;
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                    return;
                                }
                                LivingEntity live = bossOrNull();
                                Player target = live != null ? nearestPlayer(live) : null;
                                Location strikeLoc =
                                        target != null
                                                ? target.getLocation().clone()
                                                : bossLoc.clone().add((pillarIdx - 1) * 4.0d, 0, 0);
                                if (live != null) {
                                    ashvaldTargetX = strikeLoc.getX();
                                    ashvaldTargetY = strikeLoc.getY();
                                    ashvaldTargetZ = strikeLoc.getZ();
                                    pushAshvaldStateNow(live);
                                }
                                HuntGroundAoE.ZoneSpec firstSpec = HuntGroundAoE.ZoneSpec.circle(strikeLoc, 3.8d);
                                telegraph.startZone(
                                        firstSpec,
                                        14,
                                        Particle.ASH,
                                        HuntTelegraph.Kind.SLAM,
                                        true,
                                        () -> {
                                            zoneImpact(
                                                    firstSpec,
                                                    7.5d,
                                                    false,
                                                    () -> {
                                                        World w = strikeLoc.getWorld();
                                                        if (w != null) {
                                                            w.playSound(strikeLoc, Sound.ENTITY_LIGHTNING_BOLT_IMPACT, 1.1f, 0.85f);
                                                        }
                                                    },
                                                    null);
                                            if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                                return;
                                            }
                                            // 1.4s (28t) later at the EXACT same coordinates: secondary ash eruption
                                            HuntGroundAoE.ZoneSpec secondSpec =
                                                    HuntGroundAoE.ZoneSpec.circle(strikeLoc, 4.6d);
                                            telegraph.startZone(
                                                    secondSpec,
                                                    28,
                                                    Particle.LAVA,
                                                    HuntTelegraph.Kind.SLAM,
                                                    true,
                                                    () -> {
                                                        LivingEntity still = bossOrNull();
                                                        if (still != null) {
                                                            ashvaldCameraShake = 0.65f;
                                                            pushAshvaldStateNow(still);
                                                        }
                                                        zoneImpact(
                                                                secondSpec,
                                                                10.0d,
                                                                true,
                                                                () -> {
                                                                    HuntFx.ashvaldShockwaveImpact(plugin, strikeLoc, 4.6d, ashvaldPhase >= 2);
                                                                    World w = strikeLoc.getWorld();
                                                                    if (w != null) {
                                                                        w.playSound(strikeLoc, Sound.ENTITY_GENERIC_EXPLODE, 1.3f, 0.7f);
                                                                    }
                                                                },
                                                                p -> p.setFireTicks(Math.max(p.getFireTicks(), 50)));
                                                    });
                                        });
                            },
                            spawnDelay);
        }
        unlockAfter(HuntAshvaldMove.DELAYED_ASH_PILLARS.clipTicks(), gen);
    }

    /** 【初見殺し③】天墜・灰燼滅砕: 高跳躍→急降下内円5.5m大ダメージ→0.65s後に外周リング5.5m〜13m衝撃波 */
    private void ashvaldSkyMeteorSlam(LivingEntity boss, Player focus, int gen) {
        Location rawDrop = focus != null ? focus.getLocation().clone() : boss.getLocation().clone();
        Location dropLoc = clampBlinkLanding(arenaCenterOrNull(), rawDrop, arenaRadius, arenaHeight);
        int baseFlags = AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED;
        setAshvaldMotion(
                AshvaldCompanionBridge.MOTION_SKY_METEOR_SLAM,
                HuntAshvaldMove.SKY_METEOR_SLAM.durationMs(),
                dropLoc,
                0.40f,
                baseFlags);
        pushAshvaldStateNow(boss);
        warnAshvaldActionBar(boss, "⚠ 天墜・灰燼滅砕 — 外避け→着弾後内側へ！");
        World w = boss.getWorld();
        if (w != null) {
            w.playSound(boss.getLocation(), Sound.ENTITY_ENDER_DRAGON_FLAP, 1.4f, 0.6f);
        }

        // Parabolic leap over the 24t telegraph: rise to +7.5m (ticks 1-9),
        // hover at the apex (ticks 10-13), then an accelerating dive to the
        // ground drop point. Real Y is updated every tick with FLAG_AIRBORNE;
        // the tick-24 impact therefore lands on the ground without a warp.
        Location jumpOrigin = boss.getLocation().clone();
        Location dropGround = dropLoc.clone();
        float jumpYaw =
                (float)
                        Math.toDegrees(
                                Math.atan2(
                                        -(dropGround.getX() - jumpOrigin.getX()),
                                        dropGround.getZ() - jumpOrigin.getZ()));
        for (int step = 1; step <= 24; step++) {
            final int s = step;
            plugin.getServer()
                    .getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                    return;
                                }
                                LivingEntity live = bossOrNull();
                                if (live == null) {
                                    return;
                                }
                                double horizontal;
                                double height;
                                if (s <= 9) {
                                    double r = s / 9.0d;
                                    horizontal = 0.5d * r;
                                    height = 7.5d * Math.sin(r * Math.PI / 2.0d);
                                } else if (s <= 13) {
                                    horizontal = 0.5d;
                                    height = 7.5d;
                                } else {
                                    double r = (s - 13) / 11.0d;
                                    horizontal = 0.5d + 0.5d * r * r;
                                    height = 7.5d * (1.0d - r * r);
                                }
                                double ix = jumpOrigin.getX() + (dropGround.getX() - jumpOrigin.getX()) * horizontal;
                                double iz = jumpOrigin.getZ() + (dropGround.getZ() - jumpOrigin.getZ()) * horizontal;
                                Location groundSafe =
                                        clampBlinkLanding(
                                                arenaCenterOrNull(),
                                                new Location(dropGround.getWorld(), ix, dropGround.getY(), iz),
                                                arenaRadius,
                                                arenaHeight);
                                double targetAirY = dropGround.getY() + height;
                                Location aCenter = arenaCenterOrNull();
                                if (aCenter != null) {
                                    targetAirY = Math.min(targetAirY, aCenter.getY() + Math.max(2.0d, arenaHeight - 2.0d));
                                }
                                Location air =
                                        new Location(
                                                dropGround.getWorld(),
                                                groundSafe.getX(),
                                                targetAirY,
                                                groundSafe.getZ(),
                                                jumpYaw,
                                                0f);
                                if (air.getWorld() != null && !air.clone().add(0.0d, 1.0d, 0.0d).getBlock().isPassable()) {
                                    air.setY(live.getLocation().getY());
                                }
                                live.teleport(air);
                                ashvaldFlags |= AshvaldCompanionBridge.FLAG_AIRBORNE;
                                pushAshvaldStateNow(live);
                            },
                            (long) s);
        }

        HuntGroundAoE.ZoneSpec innerSpec = HuntGroundAoE.ZoneSpec.circle(dropLoc, 5.5d);
        telegraph.startZone(
                innerSpec,
                24,
                Particle.LAVA,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> {
                    if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                        return;
                    }
                    LivingEntity live = bossOrNull();
                    if (live != null) {
                        // Tick-24 dive step has already placed the boss on the ground.
                        ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                        ashvaldCameraShake = 0.90f;
                        pushAshvaldStateNow(live);
                    }
                    zoneImpact(
                            innerSpec,
                            12.5d,
                            true,
                            () -> {
                                HuntFx.ashvaldShockwaveImpact(plugin, dropLoc, 5.5d, ashvaldPhase >= 2);
                                World world = dropLoc.getWorld();
                                if (world != null) {
                                    world.playSound(dropLoc, Sound.ENTITY_GENERIC_EXPLODE, 1.7f, 0.55f);
                                }
                            },
                            p -> p.setFireTicks(Math.max(p.getFireTicks(), 80)));

                    // 0.65s (13t) later: outer expanding ring shockwave (5.5m..13.0m)
                    if (live != null) {
                        warnAshvaldActionBar(live, "⚡ 外周リング衝撃波！内側へ入れ！");
                    }
                    HuntGroundAoE.ZoneSpec outerRingSpec =
                            HuntGroundAoE.ZoneSpec.donut(dropLoc, 5.5d, 13.0d);
                    telegraph.startZone(
                            outerRingSpec,
                            13,
                            Particle.FLAME,
                            HuntTelegraph.Kind.SLAM,
                            true,
                            () -> {
                                if (live != null) {
                                    ashvaldCameraShake = 0.75f;
                                    pushAshvaldStateNow(live);
                                }
                                zoneImpact(
                                        outerRingSpec,
                                        10.5d,
                                        true,
                                        () -> {
                                            HuntFx.ashvaldShockwaveImpact(plugin, dropLoc, 13.0d, ashvaldPhase >= 2);
                                            World world = dropLoc.getWorld();
                                            if (world != null) {
                                                world.playSound(dropLoc, Sound.ENTITY_WITHER_BREAK_BLOCK, 1.5f, 0.65f);
                                            }
                                        },
                                        p -> p.setFireTicks(Math.max(p.getFireTicks(), 60)));
                            });
                });
        unlockAfter(HuntAshvaldMove.SKY_METEOR_SLAM.clipTicks(), gen);
    }

    /** 【初見殺し④】処刑の三連ディレイ＋溶鉄裂波: 遅→速→超遅3連撃＋前方18m直線溶鉄裂傷＆時間差噴火→0.9s反撃硬直 */
    private void ashvaldMoltenJudgment(LivingEntity boss, Player focus, int gen) {
        Location origin = boss.getLocation().clone();
        Vector dir = flatDir(origin);
        Location target = focus != null ? focus.getLocation() : origin.clone().add(dir.clone().multiply(8.0));
        int baseFlags = AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED;
        setAshvaldMotion(
                AshvaldCompanionBridge.MOTION_MOLTEN_JUDGMENT,
                HuntAshvaldMove.MOLTEN_JUDGMENT.durationMs(),
                target,
                0.35f,
                baseFlags);
        pushAshvaldStateNow(boss);
        warnAshvaldActionBar(boss, "⚠ 処刑の三連 — 遅→速→超遅＋18m溶鉄裂波！");

        // Hit 1 (slow: 22t): tracking turns in the first half, axis locked at
        // tick 15 (7t before impact); the floor telegraph is created at lock
        // time with the locked direction. Impact tick/range/damage unchanged.
        scheduleAshvaldTracking(gen, 15L);
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                return;
                            }
                            LivingEntity live = bossOrNull();
                            if (live == null) {
                                return;
                            }
                            rotateAshvaldTowardNearestPlayer(live);
                            Location lockedOrigin = live.getLocation().clone();
                            Vector lockedDir = flatDir(lockedOrigin);
                            HuntGroundAoE.ZoneSpec hit1 =
                                    HuntGroundAoE.ZoneSpec.cone(lockedOrigin, lockedDir.getX(), lockedDir.getZ(), 9.5d, 85.0d);
                            telegraph.startZone(
                                    hit1,
                                    7,
                                    Particle.FLAME,
                                    HuntTelegraph.Kind.SWEEP,
                                    true,
                                    () -> {
                                        LivingEntity hitLive = bossOrNull();
                                        if (hitLive != null) {
                                            ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                                            ashvaldCameraShake = 0.55f;
                                            pushAshvaldStateNow(hitLive);
                                        }
                                        zoneImpact(
                                                hit1,
                                                8.0d,
                                                false,
                                                () -> HuntFx.ashvaldSlashImpact(plugin, lockedOrigin, lockedDir, 9.5d, 85.0d, ashvaldPhase >= 2),
                                                p -> p.setFireTicks(Math.max(p.getFireTicks(), 40)));
                                    });
                        },
                        15L);

        // Hit 2 (fast: +10t, fires at tick 32)
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                return;
                            }
                            LivingEntity live = bossOrNull();
                            if (live == null) {
                                return;
                            }
                            Player f = nearestPlayer(live);
                            if (f != null) {
                                HuntAim.face(live, f.getLocation());
                            }
                            // Hit 2 windup is only 10t: one capped tracking turn at
                            // +2t, axis locked at +3t (7t before the tick-32 impact).
                            scheduleAshvaldTracking(gen, 3L);
                            plugin.getServer()
                                    .getScheduler()
                                    .runTaskLater(
                                            plugin,
                                            () -> {
                                                if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                                    return;
                                                }
                                                LivingEntity lockedLive = bossOrNull();
                                                if (lockedLive == null) {
                                                    return;
                                                }
                                                rotateAshvaldTowardNearestPlayer(lockedLive);
                                                Location o2 = lockedLive.getLocation().clone();
                                                Vector d2 = flatDir(o2);
                                                HuntGroundAoE.ZoneSpec hit2 =
                                                        HuntGroundAoE.ZoneSpec.cone(o2, d2.getX(), d2.getZ(), 9.5d, 85.0d);
                                                telegraph.startZone(
                                                        hit2,
                                                        7,
                                                        Particle.FLAME,
                                                        HuntTelegraph.Kind.SWEEP,
                                                        true,
                                                        () -> {
                                                            ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                                                            ashvaldCameraShake = 0.60f;
                                                            pushAshvaldStateNow(lockedLive);
                                                            zoneImpact(
                                                                    hit2,
                                                                    7.5d,
                                                                    false,
                                                                    () -> HuntFx.ashvaldSlashImpact(plugin, o2, d2, 9.5d, 85.0d, ashvaldPhase >= 2),
                                                                    p -> p.setFireTicks(Math.max(p.getFireTicks(), 40)));
                                                        });
                                            },
                                            3L);
                        },
                        22L);

        // Hit 3 (ultra-slow: starts at tick 32, fires at +26t = tick 58) + 18m molten fissure + delayed eruption
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                return;
                            }
                            LivingEntity live = bossOrNull();
                            if (live == null) {
                                return;
                            }
                            Player f = nearestPlayer(live);
                            if (f != null) {
                                HuntAim.face(live, f.getLocation());
                            }
                            warnAshvaldActionBar(live, "⚠ 超ディレイ3段目＋溶鉄裂波！横へ避けろ！");
                            // Hit 3 + fissure: tracking turns during the first half
                            // of the 26t windup, axis locked at +19t (7t before the
                            // tick-58 impact). Both floor telegraphs are created at
                            // lock time with the locked direction; timings unchanged.
                            scheduleAshvaldTracking(gen, 19L);
                            plugin.getServer()
                                    .getScheduler()
                                    .runTaskLater(
                                            plugin,
                                            () -> {
                                                if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                                    return;
                                                }
                                                LivingEntity lockedLive = bossOrNull();
                                                if (lockedLive == null) {
                                                    return;
                                                }
                                                rotateAshvaldTowardNearestPlayer(lockedLive);
                                                Location o3 = lockedLive.getLocation().clone();
                                                Vector d3 = flatDir(o3);
                            HuntGroundAoE.ZoneSpec hit3 =
                                    HuntGroundAoE.ZoneSpec.cone(o3, d3.getX(), d3.getZ(), 9.5d, 85.0d);
                            telegraph.startZone(
                                    hit3,
                                    7,
                                    Particle.LAVA,
                                    HuntTelegraph.Kind.SWEEP,
                                    true,
                                    () -> {
                                        ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                                        ashvaldCameraShake = 0.85f;
                                        pushAshvaldStateNow(lockedLive);
                                        zoneImpact(
                                                hit3,
                                                11.0d,
                                                true,
                                                () -> HuntFx.ashvaldSlashImpact(plugin, o3, d3, 9.5d, 85.0d, ashvaldPhase >= 2),
                                                p -> p.setFireTicks(Math.max(p.getFireTicks(), 80)));
                                    });

                            HuntGroundAoE.ZoneSpec fissureSpec =
                                    HuntGroundAoE.ZoneSpec.line(o3, d3.getX(), d3.getZ(), 18.0d, 2.8d);
                            telegraph.startZone(
                                    fissureSpec,
                                    7,
                                    Particle.LAVA,
                                    HuntTelegraph.Kind.THRUST,
                                    true,
                                    () -> {
                                        zoneImpact(
                                                fissureSpec,
                                                9.5d,
                                                false,
                                                () -> HuntFx.ashvaldFissureImpact(plugin, o3, d3, 18.0d),
                                                p -> p.setFireTicks(Math.max(p.getFireTicks(), 80)));
                                        if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                            return;
                                        }
                                        // Delayed fissure eruption (+18t)
                                        telegraph.startZone(
                                                fissureSpec,
                                                18,
                                                Particle.FLAME,
                                                HuntTelegraph.Kind.SCAR,
                                                true,
                                                () -> {
                                                    LivingEntity still = bossOrNull();
                                                    if (still != null) {
                                                        ashvaldCameraShake = 0.70f;
                                                        pushAshvaldStateNow(still);
                                                    }
                                                    zoneImpact(
                                                            fissureSpec,
                                                            8.5d,
                                                            true,
                                                            () -> {
                                                                World world = o3.getWorld();
                                                                if (world != null) {
                                                                    world.playSound(o3, Sound.ENTITY_GENERIC_EXPLODE, 1.4f, 0.75f);
                                                                }
                                                            },
                                                            p -> p.setFireTicks(Math.max(p.getFireTicks(), 80)));
                                                });
                                    });
                                            },
                                            19L);
                        },
                        32L);

        // 0.9s (18t) explicit counter-attack stagger window at tick 78..96 (strictly after tick 76 eruption)
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                return;
                            }
                            LivingEntity live = bossOrNull();
                            if (live == null) {
                                return;
                            }
                            ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_STAGGER_WINDOW;
                            ashvaldCameraShake = 0.0f;
                            syncCompanionState(live, false, virtualHealth, participantsSupplier.get(), false);
                            warnAshvaldActionBar(live, "★ 隙あり（0.9秒）！今だ、全力で反撃しろ！");
                        },
                        MOLTEN_JUDGMENT_STAGGER_TICK);

        unlockAfter(HuntAshvaldMove.MOLTEN_JUDGMENT.clipTicks(), gen);
    }

    /** 灰燼縦断斬: 14t追尾ロック→前方直線18m×半幅1.8dを7t予告し21tに縦斬り落下（第2形態は炎上50t） */
    private void ashvaldVerticalCleave(LivingEntity boss, Player focus, int gen) {
        Location origin = boss.getLocation().clone();
        Vector dir = flatDir(origin);
        Location target = focus != null ? focus.getLocation() : origin.clone().add(dir.clone().multiply(8.0));
        int baseFlags = ashvaldPhase >= 2 ? AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED : 0;
        setAshvaldMotion(
                AshvaldCompanionBridge.MOTION_ASH_VERTICAL_CLEAVE,
                HuntAshvaldMove.ASH_VERTICAL_CLEAVE.durationMs(),
                target,
                0.20f,
                baseFlags);
        pushAshvaldStateNow(boss);
        warnAshvaldActionBar(boss, "⚠ 灰燼縦断斬 — 前方直線18m！横へ避けろ！");
        World w = origin.getWorld();
        if (w != null) {
            w.playSound(origin, Sound.ITEM_TRIDENT_THUNDER, 0.9f, 0.55f);
        }

        // Tracking windup until the tick-14 lock; the line telegraph is
        // created at lock time (7t warning, tick-21 impact).
        scheduleAshvaldTracking(gen, 14L);
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                return;
                            }
                            LivingEntity live = bossOrNull();
                            if (live == null) {
                                return;
                            }
                            rotateAshvaldTowardNearestPlayer(live);
                            Location lockedOrigin = live.getLocation().clone();
                            Vector lockedDir = flatDir(lockedOrigin);
                            HuntGroundAoE.ZoneSpec spec =
                                    HuntGroundAoE.ZoneSpec.line(lockedOrigin, lockedDir.getX(), lockedDir.getZ(), 18.0d, 1.8d);
                            telegraph.startZone(
                                    spec,
                                    7,
                                    Particle.FLAME,
                                    HuntTelegraph.Kind.THRUST,
                                    true,
                                    () -> {
                                        if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                            return;
                                        }
                                        ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                                        ashvaldCameraShake = 0.75f;
                                        LivingEntity hitLive = bossOrNull();
                                        if (hitLive != null) {
                                            pushAshvaldStateNow(hitLive);
                                        }
                                        zoneImpact(
                                                spec,
                                                9.5d,
                                                false,
                                                () -> {
                                                    HuntFx.ashvaldSlashImpact(plugin, lockedOrigin, lockedDir, 18.0d, 12.0d, ashvaldPhase >= 2);
                                                    World world = lockedOrigin.getWorld();
                                                    if (world != null) {
                                                        world.playSound(lockedOrigin, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.6f, 0.5f);
                                                    }
                                                },
                                                p -> {
                                                    if (ashvaldPhase >= 2) {
                                                        p.setFireTicks(Math.max(p.getFireTicks(), 50));
                                                    }
                                                });
                                    });
                        },
                        14L);
        unlockAfter(HuntAshvaldMove.ASH_VERTICAL_CLEAVE.clipTicks(), gen);
    }

    /** 踏み込み突き: 16t足元踏み込み円5.5d→再追尾→前方直線11m突き（34t着弾） */
    private void ashvaldStompThrust(LivingEntity boss, Player focus, int gen) {
        Location origin = boss.getLocation().clone();
        Vector dir = flatDir(origin);
        Location target = focus != null ? focus.getLocation() : origin.clone().add(dir.clone().multiply(6.0));
        int baseFlags = ashvaldPhase >= 2 ? AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED : 0;
        setAshvaldMotion(
                AshvaldCompanionBridge.MOTION_STOMP_THRUST,
                HuntAshvaldMove.STOMP_THRUST.durationMs(),
                target,
                0.25f,
                baseFlags);
        pushAshvaldStateNow(boss);
        warnAshvaldActionBar(boss, "⚠ 踏み込み突き — 足元踏み→前方11m突き！離れて横へ！");
        World w = origin.getWorld();
        if (w != null) {
            w.playSound(origin, Sound.BLOCK_GRINDSTONE_USE, 1.2f, 0.6f);
        }

        // Stage 1 (tick 16): footprint stomp circle at the boss's feet.
        HuntGroundAoE.ZoneSpec stompSpec = HuntGroundAoE.ZoneSpec.circle(origin, 5.5d);
        telegraph.startZone(
                stompSpec,
                16,
                Particle.FLAME,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> {
                    if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                        return;
                    }
                    LivingEntity live = bossOrNull();
                    if (live != null) {
                        ashvaldCameraShake = 0.65f;
                        pushAshvaldStateNow(live);
                    }
                    zoneImpact(
                            stompSpec,
                            7.5d,
                            true,
                            () -> {
                                HuntFx.ashvaldShockwaveImpact(plugin, origin, 5.5d, ashvaldPhase >= 2);
                                World world = origin.getWorld();
                                if (world != null) {
                                    world.playSound(origin, Sound.ENTITY_GENERIC_EXPLODE, 1.5f, 0.6f);
                                }
                            },
                            null);
                    if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                        return;
                    }
                    // Stage 2: re-track from tick 16, lock at tick 27 (11t later)
                    // and telegraph the 11.0m thrust line for the tick-34 impact.
                    scheduleAshvaldTracking(gen, 11L);
                    plugin.getServer()
                            .getScheduler()
                            .runTaskLater(
                                    plugin,
                                    () -> {
                                        if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                            return;
                                        }
                                        LivingEntity lockedLive = bossOrNull();
                                        if (lockedLive == null) {
                                            return;
                                        }
                                        rotateAshvaldTowardNearestPlayer(lockedLive);
                                        Location lockedOrigin = lockedLive.getLocation().clone();
                                        Vector lockedDir = flatDir(lockedOrigin);
                                        HuntGroundAoE.ZoneSpec thrustSpec =
                                                HuntGroundAoE.ZoneSpec.line(lockedOrigin, lockedDir.getX(), lockedDir.getZ(), 11.0d, 1.4d);
                                        telegraph.startZone(
                                                thrustSpec,
                                                7,
                                                Particle.FLAME,
                                                HuntTelegraph.Kind.THRUST,
                                                true,
                                                () -> {
                                                    if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                                        return;
                                                    }
                                                    ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                                                    ashvaldCameraShake = 0.80f;
                                                    LivingEntity hitLive = bossOrNull();
                                                    if (hitLive != null) {
                                                        pushAshvaldStateNow(hitLive);
                                                    }
                                                    zoneImpact(
                                                            thrustSpec,
                                                            10.5d,
                                                            true,
                                                            () -> {
                                                                HuntFx.ashvaldSlashImpact(plugin, lockedOrigin, lockedDir, 11.0d, 12.0d, ashvaldPhase >= 2);
                                                                World world = lockedOrigin.getWorld();
                                                                if (world != null) {
                                                                    world.playSound(lockedOrigin, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.6f, 0.6f);
                                                                }
                                                            },
                                                            null);
                                                });
                                    },
                                    11L);
                });
        unlockAfter(HuntAshvaldMove.STOMP_THRUST.clipTicks(), gen);
    }

    /** 【第2形態】炎獄旋風: 足元円8.5d→最寄りへ3.5m旋風前進→現在位置で円9.5d二段目（40t着弾） */
    private void ashvaldInfernoWhirlwind(LivingEntity boss, Player focus, int gen) {
        Location origin = boss.getLocation().clone();
        Vector dir = flatDir(origin);
        Location target = focus != null ? focus.getLocation() : origin.clone().add(dir.clone().multiply(8.0));
        int baseFlags = ashvaldPhase >= 2 ? AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED : 0;
        setAshvaldMotion(
                AshvaldCompanionBridge.MOTION_INFERNO_WHIRLWIND,
                HuntAshvaldMove.INFERNO_WHIRLWIND.durationMs(),
                target,
                0.30f,
                baseFlags);
        pushAshvaldStateNow(boss);
        warnAshvaldActionBar(boss, "⚠ 炎獄旋風 — 円→旋風前進→二段目円！素早く離れろ！");
        World w = origin.getWorld();
        if (w != null) {
            w.playSound(origin, Sound.ITEM_FIRECHARGE_USE, 1.4f, 0.55f);
        }

        // Tick 15: footprint circle 8.5d telegraphed 7t, impacting at tick 22.
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                return;
                            }
                            LivingEntity live = bossOrNull();
                            if (live == null) {
                                return;
                            }
                            Location lockedOrigin = live.getLocation().clone();
                            HuntGroundAoE.ZoneSpec firstSpec = HuntGroundAoE.ZoneSpec.circle(lockedOrigin, 8.5d);
                            telegraph.startZone(
                                    firstSpec,
                                    7,
                                    Particle.FLAME,
                                    HuntTelegraph.Kind.SLAM,
                                    true,
                                    () -> {
                                        if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                            return;
                                        }
                                        ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                                        ashvaldCameraShake = 0.70f;
                                        LivingEntity hitLive = bossOrNull();
                                        if (hitLive != null) {
                                            pushAshvaldStateNow(hitLive);
                                        }
                                        zoneImpact(
                                                firstSpec,
                                                9.0d,
                                                false,
                                                () -> {
                                                    HuntFx.ashvaldShockwaveImpact(plugin, lockedOrigin, 8.5d, ashvaldPhase >= 2);
                                                    World world = lockedOrigin.getWorld();
                                                    if (world != null) {
                                                        world.playSound(lockedOrigin, Sound.ENTITY_GENERIC_EXPLODE, 1.4f, 0.65f);
                                                    }
                                                },
                                                p -> p.setFireTicks(Math.max(p.getFireTicks(), 40)));
                                        if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                            return;
                                        }
                                        LivingEntity mover = bossOrNull();
                                        if (mover == null) {
                                            return;
                                        }
                                        // Ticks 22-34: ease-in 3.5m advance toward the
                                        // nearest player (drag-lunge style locomotion,
                                        // arena-clamped with a block passability check).
                                        Location moveOrigin = mover.getLocation().clone();
                                        Player nearestP = nearestPlayer(mover);
                                        Vector moveDir;
                                        if (nearestP != null) {
                                            Vector to = nearestP.getLocation().toVector().subtract(moveOrigin.toVector()).setY(0);
                                            moveDir = to.lengthSquared() < 1.0e-6 ? flatDir(moveOrigin) : to.normalize();
                                        } else {
                                            moveDir = flatDir(moveOrigin);
                                        }
                                        Location moveEnd =
                                                clampBlinkLanding(
                                                        arenaCenterOrNull(),
                                                        moveOrigin.clone().add(moveDir.clone().multiply(3.5d)),
                                                        arenaRadius,
                                                        arenaHeight);
                                        float moveYaw =
                                                (float)
                                                        Math.toDegrees(
                                                                Math.atan2(-moveDir.getX(), moveDir.getZ()));
                                        java.util.concurrent.atomic.AtomicBoolean whirlBlocked =
                                                new java.util.concurrent.atomic.AtomicBoolean(false);
                                        for (int step = 1; step <= 12; step++) {
                                            final int s = step;
                                            plugin.getServer()
                                                    .getScheduler()
                                                    .runTaskLater(
                                                            plugin,
                                                            () -> {
                                                                if (closed || moveGen != gen || whirlBlocked.get() || !encounterLive.test(encounterId)) {
                                                                    return;
                                                                }
                                                                LivingEntity stepLive = bossOrNull();
                                                                if (stepLive == null) {
                                                                    return;
                                                                }
                                                                double t = s / 12.0d;
                                                                double eased = t * t;
                                                                Location interp =
                                                                        new Location(
                                                                                moveOrigin.getWorld(),
                                                                                moveOrigin.getX() + (moveEnd.getX() - moveOrigin.getX()) * eased,
                                                                                moveOrigin.getY() + (moveEnd.getY() - moveOrigin.getY()) * eased,
                                                                                moveOrigin.getZ() + (moveEnd.getZ() - moveOrigin.getZ()) * eased,
                                                                                moveYaw,
                                                                                0f);
                                                                Location safe =
                                                                        clampBlinkLanding(arenaCenterOrNull(), interp, arenaRadius, arenaHeight);
                                                                if (safe.getWorld() != null
                                                                        && (!safe.getBlock().isPassable()
                                                                                || !safe.clone().add(0.0d, 1.0d, 0.0d).getBlock().isPassable())) {
                                                                    whirlBlocked.set(true);
                                                                    return;
                                                                }
                                                                safe.setYaw(moveYaw);
                                                                safe.setPitch(0f);
                                                                stepLive.teleport(safe);
                                                                if (s % 2 == 0) {
                                                                    pushAshvaldStateNow(stepLive);
                                                                }
                                                            },
                                                            (long) s);
                                        }
                                    });
                        },
                        15L);

        // Tick 33: second circle at the boss's current position, 7t warning (tick-40 impact).
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                return;
                            }
                            LivingEntity live = bossOrNull();
                            if (live == null) {
                                return;
                            }
                            Location secondOrigin = live.getLocation().clone();
                            HuntGroundAoE.ZoneSpec secondSpec = HuntGroundAoE.ZoneSpec.circle(secondOrigin, 9.5d);
                            telegraph.startZone(
                                    secondSpec,
                                    7,
                                    Particle.FLAME,
                                    HuntTelegraph.Kind.SLAM,
                                    true,
                                    () -> {
                                        if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                            return;
                                        }
                                        ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                                        ashvaldCameraShake = 0.90f;
                                        LivingEntity hitLive = bossOrNull();
                                        if (hitLive != null) {
                                            pushAshvaldStateNow(hitLive);
                                        }
                                        zoneImpact(
                                                secondSpec,
                                                11.0d,
                                                true,
                                                () -> {
                                                    HuntFx.ashvaldShockwaveImpact(plugin, secondOrigin, 9.5d, ashvaldPhase >= 2);
                                                    World world = secondOrigin.getWorld();
                                                    if (world != null) {
                                                        world.playSound(secondOrigin, Sound.ENTITY_GENERIC_EXPLODE, 1.6f, 0.6f);
                                                    }
                                                },
                                                p -> p.setFireTicks(Math.max(p.getFireTicks(), 60)));
                                    });
                        },
                        33L);
        unlockAfter(HuntAshvaldMove.INFERNO_WHIRLWIND.clipTicks(), gen);
    }

    /** 【第2形態】十字裂き: 160°扇9mを二連（20t/30t着弾）→向き±28°交差直線14mを22t予告し52t同時爆破 */
    private void ashvaldCrossRend(LivingEntity boss, Player focus, int gen) {
        Location origin = boss.getLocation().clone();
        Vector dir = flatDir(origin);
        Location target = focus != null ? focus.getLocation() : origin.clone().add(dir.clone().multiply(8.0));
        int baseFlags = ashvaldPhase >= 2 ? AshvaldCompanionBridge.FLAG_MOLTEN_IGNITED : 0;
        setAshvaldMotion(
                AshvaldCompanionBridge.MOTION_CROSS_REND,
                HuntAshvaldMove.CROSS_REND.durationMs(),
                target,
                0.25f,
                baseFlags);
        pushAshvaldStateNow(boss);
        warnAshvaldActionBar(boss, "⚠ 十字裂き — 160°二連扇→十字直線！斜めへ避けろ！");
        World w = origin.getWorld();
        if (w != null) {
            w.playSound(origin, Sound.ITEM_TRIDENT_THUNDER, 0.9f, 0.55f);
        }

        // Fan 1: track until the tick-13 lock, 7t warning, tick-20 impact.
        scheduleAshvaldTracking(gen, 13L);
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                return;
                            }
                            LivingEntity live = bossOrNull();
                            if (live == null) {
                                return;
                            }
                            rotateAshvaldTowardNearestPlayer(live);
                            Location lockedOrigin = live.getLocation().clone();
                            Vector lockedDir = flatDir(lockedOrigin);
                            HuntGroundAoE.ZoneSpec fan1 =
                                    HuntGroundAoE.ZoneSpec.cone(lockedOrigin, lockedDir.getX(), lockedDir.getZ(), 9.0d, 80.0d);
                            telegraph.startZone(
                                    fan1,
                                    7,
                                    Particle.FLAME,
                                    HuntTelegraph.Kind.SWEEP,
                                    true,
                                    () -> {
                                        if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                            return;
                                        }
                                        ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                                        LivingEntity hitLive = bossOrNull();
                                        if (hitLive != null) {
                                            pushAshvaldStateNow(hitLive);
                                        }
                                        zoneImpact(
                                                fan1,
                                                8.0d,
                                                false,
                                                () -> {
                                                    HuntFx.ashvaldSlashImpact(plugin, lockedOrigin, lockedDir, 9.0d, 80.0d, ashvaldPhase >= 2);
                                                    World world = lockedOrigin.getWorld();
                                                    if (world != null) {
                                                        world.playSound(lockedOrigin, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.6f, 0.55f);
                                                    }
                                                },
                                                null);
                                        if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                            return;
                                        }
                                        // Fan 2: re-track briefly and re-lock at tick 23
                                        // (3t after fan 1), 7t warning, tick-30 impact.
                                        scheduleAshvaldTracking(gen, 3L);
                                        plugin.getServer()
                                                .getScheduler()
                                                .runTaskLater(
                                                        plugin,
                                                        () -> {
                                                            if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                                                return;
                                                            }
                                                            LivingEntity lockedLive2 = bossOrNull();
                                                            if (lockedLive2 == null) {
                                                                return;
                                                            }
                                                            rotateAshvaldTowardNearestPlayer(lockedLive2);
                                                            Location origin2 = lockedLive2.getLocation().clone();
                                                            Vector dir2 = flatDir(origin2);
                                                            HuntGroundAoE.ZoneSpec fan2 =
                                                                    HuntGroundAoE.ZoneSpec.cone(origin2, dir2.getX(), dir2.getZ(), 9.0d, 80.0d);
                                                            telegraph.startZone(
                                                                    fan2,
                                                                    7,
                                                                    Particle.FLAME,
                                                                    HuntTelegraph.Kind.SWEEP,
                                                                    true,
                                                                    () -> {
                                                                        if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                                                            return;
                                                                        }
                                                                        ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                                                                        LivingEntity hitLive2 = bossOrNull();
                                                                        if (hitLive2 != null) {
                                                                            pushAshvaldStateNow(hitLive2);
                                                                        }
                                                                        zoneImpact(
                                                                                fan2,
                                                                                8.0d,
                                                                                false,
                                                                                () -> {
                                                                                    HuntFx.ashvaldSlashImpact(plugin, origin2, dir2, 9.0d, 80.0d, ashvaldPhase >= 2);
                                                                                    World world = origin2.getWorld();
                                                                                    if (world != null) {
                                                                                        world.playSound(origin2, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.6f, 0.7f);
                                                                                    }
                                                                                },
                                                                                null);
                                                                        if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                                                            return;
                                                                        }
                                                                        // Tick 30: cross lines along dir2 rotated by
                                                                        // +/-28 degrees, 22t warning, simultaneous tick-52 blast.
                                                                        double crossRad = Math.toRadians(28.0d);
                                                                        double cos28 = Math.cos(crossRad);
                                                                        double sin28 = Math.sin(crossRad);
                                                                        double dx = dir2.getX() * cos28 - dir2.getZ() * sin28;
                                                                        double dz = dir2.getX() * sin28 + dir2.getZ() * cos28;
                                                                        double dx2 = dir2.getX() * cos28 + dir2.getZ() * sin28;
                                                                        double dz2 = -dir2.getX() * sin28 + dir2.getZ() * cos28;
                                                                        Vector crossDir1 = new Vector(dx, 0.0d, dz).normalize();
                                                                        Vector crossDir2 = new Vector(dx2, 0.0d, dz2).normalize();
                                                                        HuntGroundAoE.ZoneSpec cross1 =
                                                                                HuntGroundAoE.ZoneSpec.line(origin2, crossDir1.getX(), crossDir1.getZ(), 14.0d, 1.4d);
                                                                        HuntGroundAoE.ZoneSpec cross2 =
                                                                                HuntGroundAoE.ZoneSpec.line(origin2, crossDir2.getX(), crossDir2.getZ(), 14.0d, 1.4d);
                                                                        telegraph.startZone(
                                                                                cross1,
                                                                                22,
                                                                                Particle.LAVA,
                                                                                HuntTelegraph.Kind.THRUST,
                                                                                true,
                                                                                () -> {
                                                                                    if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                                                                        return;
                                                                                    }
                                                                                    ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                                                                                    ashvaldCameraShake = 0.85f;
                                                                                    LivingEntity crossLive1 = bossOrNull();
                                                                                    if (crossLive1 != null) {
                                                                                        pushAshvaldStateNow(crossLive1);
                                                                                    }
                                                                                    zoneImpact(
                                                                                            cross1,
                                                                                            11.5d,
                                                                                            true,
                                                                                            () -> {
                                                                                                HuntFx.ashvaldFissureImpact(plugin, origin2, crossDir1, 14.0d);
                                                                                                World world = origin2.getWorld();
                                                                                                if (world != null) {
                                                                                                    world.playSound(origin2, Sound.ENTITY_GENERIC_EXPLODE, 1.6f, 0.6f);
                                                                                                }
                                                                                            },
                                                                                            p -> p.setFireTicks(Math.max(p.getFireTicks(), 60)));
                                                                                });
                                                                        telegraph.startZone(
                                                                                cross2,
                                                                                22,
                                                                                Particle.LAVA,
                                                                                HuntTelegraph.Kind.THRUST,
                                                                                true,
                                                                                () -> {
                                                                                    if (closed || moveGen != gen || !encounterLive.test(encounterId)) {
                                                                                        return;
                                                                                    }
                                                                                    ashvaldFlags = baseFlags | AshvaldCompanionBridge.FLAG_SLASH_BURST;
                                                                                    ashvaldCameraShake = 0.85f;
                                                                                    LivingEntity crossLive2 = bossOrNull();
                                                                                    if (crossLive2 != null) {
                                                                                        pushAshvaldStateNow(crossLive2);
                                                                                    }
                                                                                    zoneImpact(
                                                                                            cross2,
                                                                                            11.5d,
                                                                                            true,
                                                                                            () -> {
                                                                                                HuntFx.ashvaldFissureImpact(plugin, origin2, crossDir2, 14.0d);
                                                                                                World world = origin2.getWorld();
                                                                                                if (world != null) {
                                                                                                    world.playSound(origin2, Sound.ENTITY_GENERIC_EXPLODE, 1.6f, 0.6f);
                                                                                                }
                                                                                            },
                                                                                            p -> p.setFireTicks(Math.max(p.getFireTicks(), 60)));
                                                                                });
                                                                    });
                                                        },
                                                        3L);
                                    });
                        },
                        13L);
        unlockAfter(HuntAshvaldMove.CROSS_REND.clipTicks(), gen);
    }

    private static final class HealZone {
        private final Location origin;
        private final long untilMs;

        private HealZone(Location origin, long untilMs) {
            this.origin = origin;
            this.untilMs = untilMs;
        }
    }
}
