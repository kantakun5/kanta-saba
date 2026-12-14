package dev.fugu.companion.fabric.client.boss;

import dev.fugu.companion.client.boss.AshvaldAtmosphereMath;
import dev.fugu.companion.client.boss.AshvaldAtmosphereMath.AtmosphereSnapshot;
import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.boss.BossRenderClientState.RenderSample;
import dev.fugu.companion.fabric.client.FovClientSettings;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.particles.ParticleTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Drives {@link AshvaldAtmosphereMath} from the 10Hz boss snapshots and spawns
 * falling ash (plus restrained rising embers in phase 2). The latest snapshot is
 * published through a volatile reference so the sky/fog mixins read it lock-free.
 */
public final class AshvaldAtmosphereClient {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final float TICK_DT_SECONDS = 0.05f;

    private static final AshvaldAtmosphereMath MATH = new AshvaldAtmosphereMath();
    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);
    private static final AtomicBoolean ERROR_LOGGED = new AtomicBoolean(false);

    private static volatile AtmosphereSnapshot current = AtmosphereSnapshot.INACTIVE;

    private static int tickCounter;

    private AshvaldAtmosphereClient() {}

    public static void register() {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        ClientTickEvents.END_CLIENT_TICK.register(AshvaldAtmosphereClient::onEndTick);
        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) -> reset());
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> reset());
    }

    /** Lock-free O(1) read for {@code SkyRendererMixin} / {@code FogRendererMixin}. */
    public static AtmosphereSnapshot currentSnapshot() {
        AtmosphereSnapshot snap = current;
        return snap != null ? snap : AtmosphereSnapshot.INACTIVE;
    }

    public static void reset() {
        MATH.reset();
        current = MATH.snapshot();
    }

    /** Alias following the {@code AshvaldBossRenderer.resetState()} convention. */
    public static void resetState() {
        reset();
    }

    /** Logs the first atmosphere/render failure only; never throws. */
    public static void logFailureOnce(String where, Throwable t) {
        if (ERROR_LOGGED.compareAndSet(false, true)) {
            LOG.warn("Ashvald atmosphere failed ({})", where, t);
        }
    }

    private static void onEndTick(Minecraft client) {
        try {
            tick(client);
        } catch (Throwable t) {
            logFailureOnce("tick", t);
        }
    }

    private static void tick(Minecraft client) {
        tickCounter++;
        if (client == null || client.level == null || client.player == null) {
            current = MATH.step(false, 1, false, Double.NaN, TICK_DT_SECONDS);
            return;
        }

        long nowMs = System.currentTimeMillis();
        Optional<RenderSample> opt = BossRenderClientState.get().sample(nowMs);
        if (opt.isEmpty()) {
            current = MATH.step(false, 1, false, Double.NaN, TICK_DT_SECONDS);
            return;
        }

        RenderSample sample = opt.get();
        if (nowMs - sample.lastUpdateMs() > 4000L) {
            BossRenderNetworking.clearState();
            return;
        }
        double dx = sample.renderX() - client.player.getX();
        double dy = sample.renderY() - client.player.getY();
        double dz = sample.renderZ() - client.player.getZ();
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);

        AtmosphereSnapshot snap =
                MATH.step(
                        sample.snapshot().active(),
                        sample.phase(),
                        sample.moltenIgnited(),
                        distance,
                        TICK_DT_SECONDS);
        current = snap;

        if (!sample.snapshot().active() || snap.blend() <= AshvaldAtmosphereMath.ACTIVE_BLEND_EPSILON) {
            return;
        }
        if (client.gameDirectory != null) {
            FovClientSettings.ensureLoaded(client.gameDirectory.toPath());
        }
        spawnParticles(client, sample, snap, FovClientSettings.reduceMotion());
    }

    private static void spawnParticles(
            Minecraft client, RenderSample sample, AtmosphereSnapshot snap, boolean reduceMotion) {
        if (client.level == null || client.player == null) {
            return;
        }
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        boolean phase2 = snap.phase2Blend() > 0.5f || sample.moltenIgnited() || sample.phase() >= 2;

        int ashCount = 3 + rng.nextInt(4); // 3..6 falling ash per tick
        if (phase2) {
            ashCount += 2;
        }
        if (reduceMotion) {
            ashCount = Math.max(1, ashCount / 3);
        }

        double playerX = client.player.getX();
        double playerY = client.player.getY();
        double playerZ = client.player.getZ();
        for (int i = 0; i < ashCount; i++) {
            // Mostly around the player, some around the boss, 4..16m out.
            boolean aroundBoss = i % 3 == 0;
            double cx = aroundBoss ? sample.renderX() : playerX;
            double cy = aroundBoss ? sample.renderY() : playerY;
            double cz = aroundBoss ? sample.renderZ() : playerZ;
            double angle = rng.nextDouble() * Math.PI * 2.0;
            double radius = 4.0 + rng.nextDouble() * 12.0;
            double x = cx + Math.cos(angle) * radius;
            double z = cz + Math.sin(angle) * radius;
            double y = cy + 4.8 + rng.nextDouble() * 5.5;
            double vx = (rng.nextDouble() - 0.5) * 0.02;
            double vz = (rng.nextDouble() - 0.5) * 0.02;
            double vy = -0.04 - rng.nextDouble() * 0.08;
            // B-209 V3.24: keep coarse vanilla ASH squares high in the distant upper haze
            // (>=11.5m from camera eye and >=5.5m from boss) so they never drift into
            // eye-level camera lenses as flat monochrome gray squares.
            double pdx = x - playerX;
            double pdy = y - (playerY + 1.6);
            double pdz = z - playerZ;
            if (pdx * pdx + pdy * pdy + pdz * pdz < 132.25) {
                continue;
            }
            double bdx = x - sample.renderX();
            double bdy = y - sample.renderY();
            double bdz = z - sample.renderZ();
            if (bdx * bdx + bdy * bdy + bdz * bdz < 30.25) {
                continue;
            }
            client.level.addParticle(ParticleTypes.ASH, x, y, z, vx, vy, vz);
        }

        if (phase2 && tickCounter % 2 == 0) {
            int lavaCount = reduceMotion ? 1 : 1 + rng.nextInt(2); // 1..2 every other tick
            if (reduceMotion && tickCounter % 6 != 0) {
                lavaCount = 0;
            }
            for (int i = 0; i < lavaCount; i++) {
                double angle = rng.nextDouble() * Math.PI * 2.0;
                double radius = 3.0 + rng.nextDouble() * 10.0;
                double x = sample.renderX() + Math.cos(angle) * radius;
                double z = sample.renderZ() + Math.sin(angle) * radius;
                double y = sample.renderY() + 3.6 + rng.nextDouble() * 2.5;
                // B-209 V3.24: keep rising vanilla ASH squares above eye-level and
                // >=11.5m from the camera eye / >=5.5m from the boss silhouette.
                double pdx = x - playerX;
                double pdy = y - (playerY + 1.6);
                double pdz = z - playerZ;
                if (pdx * pdx + pdy * pdy + pdz * pdz < 132.25) {
                    continue;
                }
                double bdx = x - sample.renderX();
                double bdy = y - sample.renderY();
                double bdz = z - sample.renderZ();
                if (bdx * bdx + bdy * bdy + bdz * bdz < 30.25) {
                    continue;
                }
                client.level.addParticle(
                        ParticleTypes.ASH, x, y, z, 0.0, 0.04 + rng.nextDouble() * 0.08, 0.0);
            }
        }
    }
}
