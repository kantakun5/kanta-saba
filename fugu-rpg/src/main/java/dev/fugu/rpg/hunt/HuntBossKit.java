package dev.fugu.rpg.hunt;

import dev.fugu.rpg.jobskill.JobSkillType;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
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

    /** Enchanter cover ward: Resistance II for 4 seconds (80 ticks). */
    static final int COVER_DURATION_TICKS = 80;

    static final int COVER_AMPLIFIER = 1;

    private static final int WARN_RANGE = 48;
    private static final double SPIN_RADIUS = 10.0;

    /** Physical ward application. Tests inject a recorder instead of a live potion. */
    @FunctionalInterface
    interface CoverApplier {
        void apply(Player player);
    }

    private final JavaPlugin plugin;
    private final HuntSpawner spawner;
    private final Predicate<String> encounterLive;
    private final String encounterId;
    private final UUID bossId;
    private final List<UUID> addIds;
    private final HuntTelegraph telegraph;
    private final Predicate<Player> coverAlly;
    private final CoverApplier coverApplier;

    private final HuntKitKind kind;
    private HuntPhase phase = HuntPhase.ONE;
    private boolean busy;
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
        // Legacy constructors have no encounter gate: fail closed and ward only the caster.
        this(plugin, spawner, encounterId, bossId, addIds, encounterLive, kind, player -> false);
    }

    /**
     * @param coverAlly ally eligibility for the enchanter ward. FuguRpg passes
     *     {@code HuntService#isActiveParticipantInArena(Player)} so only encounter participants
     *     standing in the live arena are warded (B-133 P2-03).
     */
    public HuntBossKit(
            JavaPlugin plugin,
            HuntSpawner spawner,
            String encounterId,
            UUID bossId,
            List<UUID> addIds,
            Predicate<String> encounterLive,
            HuntKitKind kind,
            Predicate<Player> coverAlly) {
        this(
                plugin,
                spawner,
                encounterId,
                bossId,
                addIds,
                encounterLive,
                kind,
                coverAlly,
                HuntBossKit::grantCoverEffect);
    }

    HuntBossKit(
            JavaPlugin plugin,
            HuntSpawner spawner,
            String encounterId,
            UUID bossId,
            List<UUID> addIds,
            Predicate<String> encounterLive,
            HuntKitKind kind,
            Predicate<Player> coverAlly,
            CoverApplier coverApplier) {
        this.plugin = plugin;
        this.spawner = spawner;
        this.encounterId = encounterId;
        this.bossId = bossId;
        this.addIds = addIds;
        this.encounterLive = encounterLive;
        this.kind = kind == null ? HuntKitKind.NIKILLUM : kind;
        this.telegraph = new HuntTelegraph(plugin, encounterId, encounterLive);
        this.coverAlly = coverAlly == null ? player -> false : coverAlly;
        this.coverApplier = coverApplier == null ? HuntBossKit::grantCoverEffect : coverApplier;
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
        telegraph.cancelAll();
        busy = false;
        LivingEntity boss = bossOrNull();
        if (boss != null) {
            boss.removeScoreboardTag(HARDEN_TAG);
            freezeCast(boss, false);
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
            if (kind == HuntKitKind.CHOGATH) {
                startChogath(boss, HuntChogathMove.pick(phase));
            } else {
                startMove(boss, HuntMove.pick(phase));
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
        Location land = HuntAim.landing(boss.getLocation(), focus.getLocation());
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
        Location land = HuntAim.landing(boss.getLocation(), focus.getLocation());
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

    /** Rupture 1.25s — ground spike at 0.5s. */
    private void rupture(LivingEntity boss) {
        Player focus = nearestPlayer(boss);
        Location origin = focus != null ? focus.getLocation() : boss.getLocation();
        warnNear(boss, "地割れ", "円の外へ");
        HuntFx.ruptureWindup(plugin, origin, 4.2);
        telegraph.start(
                origin,
                4.2,
                10,
                Particle.CRIT,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> slamImpact(origin.clone(), 4.2, 7.5, true));
        unlockAfter(HuntChogathMove.RUPTURE.clipTicks());
    }

    /** Vorpal Spikes 1.92s — cone of spikes. */
    private void spikes(LivingEntity boss) {
        Location origin = boss.getLocation();
        Vector dir = flatDir(origin);
        warnNear(boss, "棘", "横に一歩");
        HuntFx.spikesWindup(plugin, origin, dir);
        fanSlash(origin, dir, 8.5, 18, 3.0, 12, 5.5);
        unlockAfter(HuntChogathMove.SPIKES.clipTicks());
    }

    /** Feral Scream 2.88s — cone shout. Weakness + slowness stand in for silence. */
    private void scream(LivingEntity boss) {
        Location origin = boss.getLocation();
        Vector dir = flatDir(origin);
        warnNear(boss, "雄叫び", "横歩き");
        HuntFx.screamWindup(plugin, origin, dir, 20);
        for (int i = -2; i <= 2; i++) {
            Vector v = rotateY(dir, Math.toRadians(i * 16)).multiply(8.0);
            Location at = origin.clone().add(v).add(0, 1.0, 0);
            telegraph.start(
                    at,
                    2.4,
                    20,
                    Particle.SONIC_BOOM,
                    HuntTelegraph.Kind.THRUST,
                    true,
                    () -> {
                        slamImpact(at.clone(), 2.6, 5.0, false);
                        for (Player p : nearby(at, 2.6)) {
                            p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 80, 1, false, true, true));
                            p.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, 80, 0, false, true, true));
                        }
                    });
        }
        unlockAfter(HuntChogathMove.SCREAM.clipTicks());
    }

    /** Feast 2.50s — close bite. Extra if the target is low. */
    private void feast(LivingEntity boss) {
        Location origin = boss.getLocation();
        warnNear(boss, "捕食", "離れて");
        HuntFx.feastWindup(plugin, origin);
        telegraph.start(
                origin,
                3.8,
                24,
                Particle.FLAME,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> {
                    double dmg = 10.0;
                    Player focus = nearestPlayer(bossOrNull() == null ? boss : bossOrNull());
                    if (focus != null && focus.getHealth() / Math.max(1.0, focus.getMaxHealth()) < 0.35) {
                        dmg = 16.0;
                    }
                    slamImpact(origin.clone(), 3.8, dmg, false);
                });
        unlockAfter(HuntChogathMove.FEAST.clipTicks());
    }

    private void unlockAfter(long delayTicks) {
        plugin.getServer().getScheduler().runTaskLater(plugin, this::releaseLock, delayTicks);
    }

    private void releaseLock() {
        busy = false;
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

    /** のこぶんぶん 1.667s — first pass 0.5s, second 1.25s. Combo clip is shorter. */
    private void slash(LivingEntity boss, boolean fromCombo) {
        Location origin = boss.getLocation();
        Vector dir = flatDir(origin);
        warnNear(boss, "のこぎり", "横に一歩");
        HuntFx.slashWindup(plugin, origin, dir);
        fanSlash(origin, dir, 8.0, 20, 3.4, 10, 6.0);
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (!encounterLive.test(encounterId)) {
                                return;
                            }
                            LivingEntity living = bossOrNull();
                            if (living == null) {
                                return;
                            }
                            Location second = living.getLocation();
                            Vector d2 = flatDir(second);
                            if (fromCombo) {
                                for (int i = -2; i <= 2; i++) {
                                    Vector v = rotateY(d2, Math.toRadians(i * 22)).multiply(7.5);
                                    slamImpact(second.clone().add(v), 3.2, 5.5, false);
                                }
                                return;
                            }
                            fanSlash(second, d2, 7.5, 22, 3.2, 10, 5.5);
                        },
                        fromCombo ? 12L : 15L);
        if (!fromCombo) {
            unlockAfter(HuntMove.SLASH.clipTicks());
        }
    }

    private void fanSlash(
            Location origin,
            Vector dir,
            double reach,
            int angleStepDeg,
            double radius,
            int telegraphTicks,
            double damage) {
        for (int i = -2; i <= 2; i++) {
            Vector v = rotateY(dir, Math.toRadians(i * angleStepDeg)).multiply(reach);
            Location at = origin.clone().add(v);
            telegraph.start(
                    at,
                    radius,
                    telegraphTicks,
                    Particle.FLAME,
                    HuntTelegraph.Kind.SWEEP,
                    true,
                    () -> slamImpact(at.clone(), radius, damage, false));
        }
    }

    /** 回転はさきり 3.0s — pose 1.08s then spin stays hot. */
    private void spin(LivingEntity boss) {
        Location origin = boss.getLocation();
        warnNear(boss, "回転はさみ", "円の外へ");
        HuntFx.spinWindup(plugin, origin, SPIN_RADIUS);
        telegraph.start(
                origin,
                SPIN_RADIUS,
                22,
                Particle.CRIT,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> slamImpact(origin.clone(), SPIN_RADIUS, 7.5, true));
        telegraph.start(
                origin,
                SPIN_RADIUS,
                34,
                Particle.CRIT,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> slamImpact(origin.clone(), SPIN_RADIUS, 4.0, false));
        telegraph.start(
                origin,
                SPIN_RADIUS,
                48,
                Particle.CRIT,
                HuntTelegraph.Kind.SLAM,
                true,
                () -> slamImpact(origin.clone(), SPIN_RADIUS, 4.0, false));
        unlockAfter(HuntMove.SPIN.clipTicks());
    }

    /** すごいビーム 2.625s — float then fire ~1.67s. */
    private void beam(LivingEntity boss, boolean fromCombo) {
        Location origin = boss.getLocation();
        Vector dir = flatDir(origin);
        warnNear(boss, "ビーム", "横歩き");
        Vector lift = boss.getVelocity();
        boss.setVelocity(new Vector(lift.getX() * 0.2, 0.42, lift.getZ() * 0.2));
        int warnTicks = fromCombo ? 30 : 33;
        HuntFx.beamWindup(plugin, origin, dir, warnTicks);
        for (int i = 1; i <= 8; i++) {
            Location at = origin.clone().add(dir.clone().multiply(i * 2.0)).add(0, 1.2, 0);
            telegraph.start(
                    at,
                    2.0,
                    warnTicks,
                    Particle.END_ROD,
                    HuntTelegraph.Kind.THRUST,
                    true,
                    () -> slamImpact(at.clone(), 2.2, 8.0, false));
        }
        if (!fromCombo) {
            unlockAfter(HuntMove.BEAM.clipTicks());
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

    private void slamImpact(Location origin, double radius, double damage, boolean launch) {
        if (!encounterLive.test(encounterId)) {
            return;
        }
        World world = origin.getWorld();
        if (world == null) {
            return;
        }
        HuntFx.impact(origin, radius, launch);
        double r2 = radius * radius;
        LivingEntity source = bossOrNull();
        for (Player p : nearby(origin, WARN_RANGE)) {
            if (p.getLocation().distanceSquared(origin) > r2) {
                continue;
            }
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
                    p.setVelocity(push.normalize().multiply(1.05).setY(1.15));
                } else {
                    p.setVelocity(new Vector(0, 1.15, 0));
                }
                HuntHud.flash(p, "回転ではじかれた");
            } else if (launch) {
                HuntHud.flash(p, "支えで打ち上げを受けた");
            } else {
                Vector push = p.getLocation().toVector().subtract(origin.toVector()).setY(0);
                if (push.lengthSquared() > 1.0e-6 && !braced(p)) {
                    p.setVelocity(push.normalize().multiply(0.85).setY(0.35));
                }
            }
        }
        detonateAddsIn(origin, radius);
    }

    private void detonateAddsIn(Location origin, double radius) {
        pruneAdds();
        double r2 = radius * radius;
        Iterator<UUID> it = addIds.iterator();
        while (it.hasNext()) {
            UUID id = it.next();
            Entity e = Bukkit.getEntity(id);
            if (!(e instanceof LivingEntity living) || living.isDead()) {
                it.remove();
                continue;
            }
            if (living.getLocation().distanceSquared(origin) > r2) {
                continue;
            }
            Location at = living.getLocation();
            HuntFx.addPop(at);
            LivingEntity source = bossOrNull();
            for (Player p : nearby(living.getLocation(), 4)) {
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
        for (int i = 0; i < n; i++) {
            double ang = (Math.PI * 2 * i) / Math.max(1, n);
            double dist = 6.0 + (i % 3) * 2.5;
            Location at = base.clone().add(Math.cos(ang) * dist, 0, Math.sin(ang) * dist);
            boolean hide = stealthLeft > 0;
            if (hide) {
                stealthLeft--;
            }
            addIds.add(spawner.spawnAdd(at, 28.0, hide).getUniqueId());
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
                living.customName(Component.text("ゾンビ眷属", NamedTextColor.DARK_GRAY));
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
                            || p.hasPotionEffect(PotionEffectType.WEAKNESS);
            p.removePotionEffect(PotionEffectType.SLOWNESS);
            p.removePotionEffect(PotionEffectType.WEAKNESS);
            if (had) {
                hit = true;
            }
        }
        if (hit) {
            HuntHud.flash(caster, "支援+  解毒 — 雄叫びを消した");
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
        // B-133: only a real SLAM/THRUST warning counts as effective support.
        return ok;
    }

    private boolean enchanterCover(Player caster) {
        boolean ok =
                telegraph.has(HuntTelegraph.Kind.SLAM) || telegraph.has(HuntTelegraph.Kind.THRUST);
        if (ok) {
            // B-133 P2-03: only the caster and participants standing in the live arena.
            for (Player target : coverTargets(caster)) {
                coverApplier.apply(target);
            }
            HuntHud.flash(caster, "支援+  膜で被弾に備えた");
        }
        return ok;
    }

    /**
     * The caster plus living allies within 8m that pass {@link #coverAlly}.
     *
     * <p>{@code coverAlly} is {@code HuntService#isActiveParticipantInArena(Player)} in production,
     * so nearby non-participants and players outside the arena never receive the ward.
     */
    List<Player> coverTargets(Player caster) {
        List<Player> targets = new ArrayList<>();
        if (caster == null) {
            return targets;
        }
        UUID casterId = caster.getUniqueId();
        targets.add(caster);
        Set<UUID> seen = new HashSet<>();
        seen.add(casterId);
        for (Player ally : nearby(caster.getLocation(), 8.0)) {
            UUID allyId = ally.getUniqueId();
            if (allyId.equals(casterId) || ally.isDead() || !seen.add(allyId)) {
                continue;
            }
            if (coverAlly.test(ally)) {
                targets.add(ally);
            }
        }
        return targets;
    }

    /** Resistance II for 4s (80 ticks) on a covered target. */
    private static void grantCoverEffect(Player player) {
        player.addPotionEffect(
                new PotionEffect(
                        PotionEffectType.RESISTANCE,
                        COVER_DURATION_TICKS,
                        COVER_AMPLIFIER,
                        false,
                        true,
                        true));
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

    private static Vector rotateY(Vector dir, double yaw) {
        double c = Math.cos(yaw);
        double s = Math.sin(yaw);
        return new Vector(dir.getX() * c - dir.getZ() * s, 0, dir.getX() * s + dir.getZ() * c);
    }

    private static List<Player> nearby(Location origin, double radius) {
        List<Player> out = new ArrayList<>();
        if (origin.getWorld() == null) {
            return out;
        }
        double r2 = radius * radius;
        for (Player p : origin.getWorld().getPlayers()) {
            if (p.getLocation().distanceSquared(origin) <= r2) {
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
        if (Bukkit.getEntity(bossId) instanceof LivingEntity living) {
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
