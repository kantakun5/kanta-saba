package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Ground warning rings. Particles every 4 ticks until impact. Block-safe. */
public final class HuntTelegraph {
    public enum Kind {
        SLAM,
        SWEEP,
        THRUST,
        SCAR,
        RIPPLE,
        LANDING
    }

    public static final class Ring {
        private final Location origin;
        private final double radius;
        private final Kind kind;
        private final Particle particle;
        private volatile boolean cancelled;
        private volatile boolean revealed;
        private volatile boolean impacted;
        private volatile BukkitTask task;
        private volatile BukkitTask impactTask;

        private Ring(Location origin, double radius, Kind kind, Particle particle, boolean revealed) {
            this.origin = origin.clone();
            this.radius = radius;
            this.kind = kind;
            this.particle = particle;
            this.revealed = revealed;
        }

        public Location origin() {
            return origin.clone();
        }

        public double radius() {
            return radius;
        }

        public Kind kind() {
            return kind;
        }

        public boolean cancelled() {
            return cancelled;
        }

        public boolean revealed() {
            return revealed;
        }

        public void reveal() {
            revealed = true;
        }

        public void cancel() {
            cancelled = true;
            if (task != null) {
                task.cancel();
            }
            if (impactTask != null) {
                impactTask.cancel();
            }
        }

        public boolean contains(Location at) {
            if (at.getWorld() == null || origin.getWorld() == null || at.getWorld() != origin.getWorld()) {
                return false;
            }
            return at.distanceSquared(origin) <= radius * radius;
        }
    }

    private final JavaPlugin plugin;
    private final Predicate<String> encounterLive;
    private final String encounterId;
    private final List<Ring> rings = new CopyOnWriteArrayList<>();

    public HuntTelegraph(JavaPlugin plugin, String encounterId, Predicate<String> encounterLive) {
        this.plugin = plugin;
        this.encounterId = encounterId;
        this.encounterLive = encounterLive;
    }

    public Ring start(
            Location origin,
            double radius,
            int telegraphTicks,
            Particle particle,
            Kind kind,
            boolean revealed,
            Runnable onImpact) {
        Ring ring = new Ring(origin, radius, kind, particle, revealed);
        rings.add(ring);
        ring.task =
                plugin.getServer()
                        .getScheduler()
                        .runTaskTimer(plugin, () -> pulseDraw(ring), 0L, 4L);
        long delay = impactDelayTicks(telegraphTicks);
        ring.impactTask =
                plugin.getServer().getScheduler().runTaskLater(plugin, () -> fireImpact(ring, onImpact), delay);
        return ring;
    }

    /** Particles every 4 ticks; impact fires at this exact delay. */
    static long impactDelayTicks(int telegraphTicks) {
        return Math.max(1L, telegraphTicks);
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
        return n;
    }

    public void cancelAll() {
        for (Ring r : rings) {
            r.cancel();
        }
        rings.clear();
    }

    static void drawStatic(Location origin, double radius, Particle particle, int points) {
        World world = origin.getWorld();
        if (world == null) {
            return;
        }
        int n = Math.max(8, points);
        for (int i = 0; i < n; i++) {
            double a = i * (Math.PI * 2 / n);
            world.spawnParticle(
                    particle,
                    origin.clone().add(Math.cos(a) * radius, 0.15, Math.sin(a) * radius),
                    2,
                    0.04,
                    0.04,
                    0.04,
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
        draw(ring);
        HuntFx.telegraphExtra(ring.origin(), ring.radius(), ring.kind());
    }

    private void fireImpact(Ring ring, Runnable onImpact) {
        if (ring.cancelled || ring.impacted || !encounterLive.test(encounterId)) {
            stop(ring);
            return;
        }
        ring.impacted = true;
        stop(ring);
        if (!ring.cancelled && encounterLive.test(encounterId)) {
            onImpact.run();
        }
    }

    private void stop(Ring ring) {
        rings.remove(ring);
        if (ring.task != null) {
            ring.task.cancel();
        }
        if (ring.impactTask != null) {
            ring.impactTask.cancel();
        }
    }

    private static void draw(Ring ring) {
        int points = ring.revealed ? 36 : 10;
        Particle p = ring.revealed ? ring.particle : Particle.SMOKE;
        drawStatic(ring.origin, ring.radius, p, points);
        if (ring.revealed && ring.kind == Kind.SCAR) {
            World world = ring.origin.getWorld();
            if (world != null) {
                world.spawnParticle(Particle.END_ROD, ring.origin.clone().add(0, 0.4, 0), 2, 0.1, 0.2, 0.1, 0);
            }
        }
    }
}
