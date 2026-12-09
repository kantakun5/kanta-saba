package dev.fugu.rpg.hunt;

import dev.fugu.rpg.jobskill.JobSkillType;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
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
    private final java.util.function.Supplier<java.util.Optional<Location>> arenaSupplier;
    private final double arenaRadius;
    private final double arenaHeight;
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
            java.util.function.Supplier<java.util.Optional<Location>> arenaSupplier,
            double arenaRadius,
            double arenaHeight) {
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
        this.telegraph = new HuntTelegraph(plugin, encounterId, encounterLive);
        long now = System.currentTimeMillis();
        this.nextSummonMs = now + 10_000L;
        this.recoverUntilMs = now + 4_000L;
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
        telegraph.cancelAll();
        busy = false;
        LivingEntity boss = bossOrNull();
        if (boss != null) {
            boss.removeScoreboardTag(HARDEN_TAG);
        }
    }

    public double incomingMultiplier() {
        return 1.0d;
    }

    public boolean hardened() {
        return false;
    }

    public String hudHint() {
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
        if (!busy && nowMs >= recoverUntilMs) {
            switch (kind) {
                case CHOGATH -> startChogath(boss, HuntChogathMove.pick(phase));
                case IGNIS_REX -> startIgnis(boss, HuntIgnisMove.pick(phase));
                case GLACIES_MECH -> startGlacies(boss, HuntGlaciesMove.pick(phase));
                case NIKILLUM -> startMove(boss, HuntMove.pick(phase));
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
                () -> zoneImpact(
                        spec,
                        5.5,
                        false,
                        () -> HuntFx.abyssalSlashImpact(plugin, origin, dir, 11.0, 42.0),
                        null));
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
                () -> zoneImpact(
                        spec,
                        7.5,
                        false,
                        () -> HuntFx.flameSweepImpact(plugin, origin, dir, 12.5, 42.0),
                        p -> p.setFireTicks(Math.max(p.getFireTicks(), 60))));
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
                            HuntHud.flash(p, "安全リングでノヴァを回避！");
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
                            HuntHud.flash(p, "氷牢に拘束された！");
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
                            HuntHud.flash(p, "内側でブリザードを回避！");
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
            HuntHud.flash(p, "応急で耐えた");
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
        Location origin = boss.getLocation().clone();
        Vector dir = flatDir(origin);
        warnNear(boss, "のこぎり", "横に一歩");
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
                                    () -> zoneImpact(
                                            secondSpec,
                                            5.5,
                                            false,
                                            () -> HuntFx.abyssalSlashImpact(plugin, second, d2, 10.0, 50.0),
                                            null));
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
                () -> zoneImpact(
                        spec,
                        8.0,
                        false,
                        () -> HuntFx.abyssalBeamImpact(plugin, origin, dir, 18.0),
                        null));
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
                HuntHud.flash(p, "吹き飛ばされた");
            } else if (launch) {
                HuntHud.flash(p, "支えで打ち上げを受けた");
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
                HuntHud.flash(p, "眷属が巻き込まれた");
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
            HuntHud.flash(caster, "支援+  薙ぎで円の中を払った");
        }
        return hit;
    }

    private boolean interruptBeam(Player caster) {
        int n = telegraph.cancel(HuntTelegraph.Kind.THRUST);
        if (n <= 0) {
            return false;
        }
        HuntHud.flash(caster, "支援+  急所で直線を崩した");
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
        HuntHud.flash(caster, "支援+  足元崩しで着地を崩した");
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
            HuntHud.flash(caster, "支援+  支え — 回転に備えた");
        }
        return danger;
    }

    private boolean plantHeal(Player caster) {
        healZones.add(new HealZone(caster.getLocation().clone(), System.currentTimeMillis() + 16_000L));
        boolean danger =
                telegraph.has(HuntTelegraph.Kind.SLAM) || telegraph.has(HuntTelegraph.Kind.THRUST);
        if (danger) {
            HuntHud.flash(caster, "支援+  再生の種 — ゾーンで踏みとどまれる");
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
        HuntHud.flash(caster, "支援+  投網で眷属を寄せた");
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
            HuntHud.flash(caster, "支援+  洞窟見え — 潜伏眷属を見た");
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
        HuntHud.flash(caster, "支援+  囮 — 視線を引いた");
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
            p.setFreezeTicks(0);
            p.setFireTicks(0);
            if (had) {
                hit = true;
            }
        }
        if (hit) {
            HuntHud.flash(caster, "支援+  解毒 — 状態異常を消した");
        }
        return hit || telegraph.has(HuntTelegraph.Kind.THRUST);
    }

    private boolean smithWindow(Player caster) {
        if (!busy) {
            return false;
        }
        HuntHud.flash(caster, "支援+  砥ぎ — 隙に備え");
        return true;
    }

    private boolean personalSurvive(Player caster) {
        clutch.put(caster.getUniqueId(), 1);
        boolean ok =
                telegraph.has(HuntTelegraph.Kind.SLAM) || telegraph.has(HuntTelegraph.Kind.THRUST);
        if (ok) {
            HuntHud.flash(caster, "支援+  応急 — 次の1発");
        }
        return true;
    }

    private boolean enchanterCover(Player caster) {
        boolean ok =
                telegraph.has(HuntTelegraph.Kind.SLAM) || telegraph.has(HuntTelegraph.Kind.THRUST);
        if (ok) {
            HuntHud.flash(caster, "支援+  膜で被弾に備えた");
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

    private void warnNear(LivingEntity boss, String title, String sub) {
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

    private static final class HealZone {
        private final Location origin;
        private final long untilMs;

        private HealZone(Location origin, long untilMs) {
            this.origin = origin;
            this.untilMs = untilMs;
        }
    }
}
