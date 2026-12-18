package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Ground warning telegraphs backed by {@link HuntGroundAoE} glowing red BlockDisplay zones.
 *
 * <p>Charge progress interpolates smoothly every 2 ticks ({@code 0% -> 100%}) until impact and
 * closes all display entities immediately on impact, cancel, or encounter shutdown.
 */
public final class HuntTelegraph {
    public static final long PROGRESS_PERIOD_TICKS = 2L;

    public enum Kind {
        SLAM,
        SWEEP,
        THRUST,
        SCAR,
        RIPPLE,
        LANDING
    }

    public static final class Ring {
        private final HuntGroundAoE.ZoneSpec spec;
        private final Location origin;
        private final double radius;
        private final Kind kind;
        private final Particle particle;
        private final long durationTicks;
        private volatile boolean cancelled;
        private volatile boolean revealed;
        private volatile boolean impacted;
        private volatile int pulseIndex;
        private volatile HuntGroundAoE.Zone zone;
        private volatile BukkitTask task;
        private volatile BukkitTask impactTask;
        private final int startTick;
        private final double groundY;
        private boolean companionDrawn;

        Ring(
                HuntGroundAoE.ZoneSpec spec,
                Kind kind,
                Particle particle,
                boolean revealed,
                long durationTicks,
                boolean companionDrawn,
                int startTick) {
            this.spec = spec;
            this.origin = spec.anchor() == null ? null : spec.anchor().clone();
            this.radius = spec.boundingRadius();
            this.kind = kind;
            this.particle = particle;
            this.revealed = revealed;
            this.durationTicks = Math.max(1L, durationTicks);
            this.companionDrawn = companionDrawn;
            this.startTick = startTick;
            this.groundY = companionDrawn ? HuntGroundAoE.resolveGroundY(origin) : 0;
        }

        boolean companionDrawn() {
            return companionDrawn && revealed && !cancelled && !impacted;
        }

        int elapsedTicks(int tick) {
            return Math.clamp(tick - startTick, 0, (int) durationTicks);
        }

        int durationTicks() {
            return (int) durationTicks;
        }

        double groundY() {
            return groundY;
        }

        void useWorldDisplay() {
            if (companionDrawn()) {
                companionDrawn = false;
                reveal();
            }
        }

        public Location origin() {
            return origin == null ? null : origin.clone();
        }

        public double radius() {
            return radius;
        }

        public Kind kind() {
            return kind;
        }

        public HuntGroundAoE.ZoneSpec spec() {
            return spec;
        }

        public HuntGroundAoE.Zone zone() {
            return zone;
        }

        public boolean cancelled() {
            return cancelled;
        }

        public boolean revealed() {
            return revealed;
        }

        public void reveal() {
            revealed = true;
            if (!companionDrawn && !cancelled && !impacted && zone == null && spec != null) {
                zone = HuntGroundAoE.spawn(spec);
            }
        }

        public void cancel() {
            cancelled = true;
            closeZone();
            if (task != null) {
                task.cancel();
            }
            if (impactTask != null) {
                impactTask.cancel();
            }
        }

        private void closeZone() {
            HuntGroundAoE.Zone activeZone = zone;
            zone = null;
            if (activeZone != null) {
                activeZone.close();
            }
        }

        public boolean contains(Location at) {
            if (spec != null) {
                return spec.contains(at);
            }
            if (at == null || origin == null || at.getWorld() == null || origin.getWorld() == null
                    || at.getWorld() != origin.getWorld()) {
                return false;
            }
            return at.distanceSquared(origin) <= radius * radius;
        }
    }

    private final JavaPlugin plugin;
    private final Predicate<String> encounterLive;
    private final String encounterId;
    private final List<Ring> rings = new CopyOnWriteArrayList<>();
    private final Consumer<List<Ring>> zoneSync;

    public HuntTelegraph(JavaPlugin plugin, String encounterId, Predicate<String> encounterLive) {
        this(plugin, encounterId, encounterLive, null);
    }

    HuntTelegraph(JavaPlugin plugin, String encounterId, Predicate<String> encounterLive,
            Consumer<List<Ring>> zoneSync) {
        this.plugin = plugin;
        this.encounterId = encounterId;
        this.encounterLive = encounterLive;
        this.zoneSync = zoneSync;
    }

    void syncZones() {
        if (zoneSync != null) {
            zoneSync.accept(live());
        }
    }

    public Ring start(
            Location origin,
            double radius,
            int telegraphTicks,
            Particle particle,
            Kind kind,
            boolean revealed,
            Runnable onImpact) {
        return startZone(
                HuntGroundAoE.ZoneSpec.circle(origin, radius),
                telegraphTicks,
                particle,
                kind,
                revealed,
                onImpact);
    }

    public Ring startZone(
            HuntGroundAoE.ZoneSpec spec,
            int telegraphTicks,
            Particle particle,
            Kind kind,
            boolean revealed,
            Runnable onImpact) {
        long delay = impactDelayTicks(telegraphTicks);
        boolean companion = zoneSync != null && revealed;
        Ring ring = new Ring(spec, kind, particle, revealed, delay, companion,
                companion ? org.bukkit.Bukkit.getCurrentTick() : 0);
        if (revealed && !ring.companionDrawn()) {
            ring.zone = HuntGroundAoE.spawn(spec);
        }
        rings.add(ring);
        ring.task =
                plugin.getServer()
                        .getScheduler()
                        .runTaskTimer(plugin, () -> pulseDraw(ring), 0L, PROGRESS_PERIOD_TICKS);
        ring.impactTask =
                plugin.getServer()
                        .getScheduler()
                        .runTaskLater(plugin, () -> fireImpact(ring, onImpact), delay);
        syncZones();
        return ring;
    }

    /** Charge updates every 2 ticks; impact fires at this exact delay. */
    static long impactDelayTicks(int telegraphTicks) {
        return Math.max(1L, telegraphTicks);
    }

    /** Normalized {@code [0..1]} windup progress for the given elapsed and total ticks. */
    static double progressForTicks(long elapsedTicks, long totalTicks) {
        if (totalTicks <= 0L) {
            return 1.0d;
        }
        return HuntGroundAoE.clampProgress((double) elapsedTicks / (double) totalTicks);
    }

    public boolean has(Kind kind) {
        for (Ring r : rings) {
            if (r.kind == kind && !r.cancelled && !r.impacted) {
                return true;
            }
        }
        return false;
    }

    public List<Ring> of(Kind kind) {
        List<Ring> out = new ArrayList<>();
        for (Ring r : rings) {
            if (r.kind == kind && !r.cancelled && !r.impacted) {
                out.add(r);
            }
        }
        return out;
    }

    public List<Ring> live() {
        List<Ring> out = new ArrayList<>();
        for (Ring r : rings) {
            if (!r.cancelled && !r.impacted) {
                out.add(r);
            }
        }
        return out;
    }

    public int cancel(Kind kind) {
        int n = 0;
        for (Ring r : new ArrayList<>(rings)) {
            if (r.kind != kind || r.cancelled || r.impacted) {
                continue;
            }
            r.cancel();
            rings.remove(r);
            n++;
        }
        if (n > 0) {
            syncZones();
        }
        return n;
    }

    public void cancelAll() {
        for (Ring r : new ArrayList<>(rings)) {
            r.cancel();
        }
        rings.clear();
        syncZones();
    }

    static void drawStatic(Location origin, double radius, Particle particle, int points) {
        World world = origin == null ? null : origin.getWorld();
        if (world == null) {
            return;
        }
        int n = Math.max(8, points);
        for (int i = 0; i < n; i++) {
            double a = i * (Math.PI * 2 / n);
            world.spawnParticle(
                    particle,
                    origin.clone().add(Math.cos(a) * radius, 0.15, Math.sin(a) * radius),
                    1,
                    0.03,
                    0.02,
                    0.03,
                    0,
                    null,
                    true);
        }
    }

    private void pulseDraw(Ring ring) {
        if (ring.cancelled || ring.impacted || !encounterLive.test(encounterId)) {
            stop(ring);
            return;
        }
        int idx = ring.pulseIndex++;
        long elapsed = idx * PROGRESS_PERIOD_TICKS;
        double progress = progressForTicks(elapsed, ring.durationTicks);
        HuntGroundAoE.Zone activeZone = ring.zone;
        if (ring.revealed && activeZone != null) {
            activeZone.updateProgress(progress);
        }
        if (!ring.companionDrawn() && (idx & 1) == 0) {
            drawAccent(ring);
        }
    }

    private void fireImpact(Ring ring, Runnable onImpact) {
        if (ring.cancelled || ring.impacted || !encounterLive.test(encounterId)) {
            stop(ring);
            return;
        }
        ring.impacted = true;
        stop(ring);
        if (!ring.cancelled && encounterLive.test(encounterId) && onImpact != null) {
            onImpact.run();
        }
    }

    private void stop(Ring ring) {
        rings.remove(ring);
        ring.closeZone();
        if (ring.task != null) {
            ring.task.cancel();
        }
        if (ring.impactTask != null) {
            ring.impactTask.cancel();
        }
        syncZones();
    }

    private static void drawAccent(Ring ring) {
        if (ring.origin == null || ring.origin.getWorld() == null) {
            return;
        }
        if (!ring.revealed) {
            drawStatic(ring.origin, ring.radius, Particle.SMOKE, 10);
            return;
        }
        if (ring.spec != null && ring.spec.shape() == HuntGroundAoE.Shape.CIRCLE) {
            HuntFx.telegraphExtra(ring.origin(), ring.radius(), ring.kind());
        }
        if (ring.kind == Kind.SCAR) {
            World world = ring.origin.getWorld();
            world.spawnParticle(
                    Particle.END_ROD, ring.origin.clone().add(0, 0.35, 0), 2, 0.08, 0.12, 0.08, 0, null, true);
        }
    }
}
