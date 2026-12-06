package dev.fugu.companion.client.koma;

import dev.fugu.companion.client.koma.KomaSnapshot.BattleView;
import dev.fugu.companion.client.koma.KomaSnapshot.ParticipantView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;

/**
 * Deterministic 60fps 2D spinning-top stadium physics engine for Koma Battle.
 * Pure Java (zero Minecraft/Fabric imports).
 */
public final class KomaPhysicsEngine {
    public static final int[] KOMA_TEAM_COLORS = {
        0xFFB02E26, // Crimson Red
        0xFF3C44AA, // Royal Blue
        0xFF47A036, // Emerald Green
        0xFFD4921D, // Warm Amber Gold
        0xFF7B3FA0, // Amethyst Purple
        0xFF168A8A, // Teal Cyan
        0xFFD96A1E, // Burnt Orange
        0xFFC85A7C  // Rose Pink
    };

    private static final int[] CONFETTI_COLORS = {
        0xFFE0A838, // Gold
        0xFF47A036, // Emerald
        0xFF3B8AC4, // Sky Blue
        0xFFD95F43, // Coral
        0xFFF4EAD2  // Parchment Cream
    };

    private static final int[] SPARK_COLORS = {
        0xFFFFC845, // Fiery Gold
        0xFFFF822E, // Blaze Orange
        0xFFFFF4D6  // Warm White
    };

    private static final float HITSTOP_FREEZE_SEC = 0.045f;
    private static final float HITSTOP_CATCHUP_SEC = 0.120f;
    private static final float KO_FADE_SEC = 0.55f;
    public static final float MIN_ACTIVE_SEPARATION = 0.44f;
    private static final float MAX_ACTIVE_RADIUS = 0.84f;
    private static final int TRAIL_POINTS = 12;
    private static final float TRAIL_DT_SEC = 0.018f;

    public enum SoundCue {
        CLASH,
        KNOCKOUT,
        VICTORY
    }

    public record TrailPoint(float x, float y, float alpha) {}

    public record TopPose(
            UUID playerId,
            String name,
            String mvpLabel,
            int colorIndex,
            float x,
            float y,
            float angleRad,
            float spinSpeed,
            float wobble,
            float scale,
            float alpha,
            boolean knockedOut,
            boolean winner,
            List<TrailPoint> trail) {}

    public record Particle(
            float x, float y, float size, int argb, float alpha, boolean confetti) {}

    public record Shockwave(float x, float y, float radius, float alpha, int argb) {}

    public record ClashEvent(
            float timeSec, float x, float y, float intensity, UUID knockedOutPlayerId) {}

    public record FrameState(
            String subPhase,
            float progress,
            float shakeX,
            float shakeY,
            boolean winnerBannerVisible,
            List<TopPose> tops,
            List<Particle> particles,
            List<Shockwave> shockwaves,
            String calloutText,
            UUID winnerId,
            String winnerName) {}

    private record Waypoint(float timeSec, float x, float y, float swirl) {}

    private record SparkSpec(
            float vx, float vy, float size, int argb, float maxLifeSec) {}

    private record ConfettiSpec(
            float angle, float r0, float vr, float swirl, float size, int argb, float phase) {}

    private static final class ContenderPlan {
        final UUID playerId;
        final String name;
        final String mvpLabel;
        final int colorIndex;
        final float baseAngle;
        final float spinDir;
        final float baseOmega;
        final boolean isWinner;
        float koTimeSec = Float.POSITIVE_INFINITY;
        float koX;
        float koY;
        float koDirX;
        float koDirY;
        final List<Waypoint> waypoints = new ArrayList<>();

        ContenderPlan(
                UUID playerId,
                String name,
                String mvpLabel,
                int colorIndex,
                float baseAngle,
                float spinDir,
                float baseOmega,
                boolean isWinner) {
            this.playerId = playerId;
            this.name = name;
            this.mvpLabel = mvpLabel;
            this.colorIndex = colorIndex;
            this.baseAngle = baseAngle;
            this.spinDir = spinDir;
            this.baseOmega = baseOmega;
            this.isWinner = isWinner;
        }
    }

    private final float durSec;
    private final float tLaunchEnd;
    private final float tVictoryStart;
    private final UUID winnerId;
    private final String winnerName;
    private final List<ContenderPlan> contenders;
    private final List<ClashEvent> clashes;
    private final List<List<SparkSpec>> clashSparks;
    private final List<ConfettiSpec> victoryConfetti;

    private KomaPhysicsEngine(
            float durSec,
            float tLaunchEnd,
            float tVictoryStart,
            UUID winnerId,
            String winnerName,
            List<ContenderPlan> contenders,
            List<ClashEvent> clashes,
            List<List<SparkSpec>> clashSparks,
            List<ConfettiSpec> victoryConfetti) {
        this.durSec = durSec;
        this.tLaunchEnd = tLaunchEnd;
        this.tVictoryStart = tVictoryStart;
        this.winnerId = winnerId;
        this.winnerName = winnerName;
        this.contenders = contenders;
        this.clashes = clashes;
        this.clashSparks = clashSparks;
        this.victoryConfetti = victoryConfetti;
    }

    public static int teamColor(int colorIndex) {
        return KOMA_TEAM_COLORS[Math.floorMod(colorIndex, KOMA_TEAM_COLORS.length)];
    }
    public static KomaPhysicsEngine create(BattleView battle, List<ParticipantView> participants) {
        long seed = battle == null ? 0L : battle.battleSeed();
        float durSec = battle == null ? 4.2f : Math.max(2.0f, battle.durationMs() / 1000.0f);
        float tLaunchEnd = durSec * 0.22f;
        float tVictoryStart = durSec * 0.80f;
        SplittableRandom rng = new SplittableRandom(seed ^ 0x9E3779B97F4A7C15L);

        Map<UUID, ParticipantView> partMap = new HashMap<>();
        if (participants != null) {
            for (ParticipantView pv : participants) {
                if (pv != null && pv.playerId() != null) {
                    partMap.putIfAbsent(pv.playerId(), pv);
                }
            }
        }

        List<UUID> rawContenders = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        if (battle != null && battle.contenderIds() != null) {
            for (UUID id : battle.contenderIds()) {
                if (id != null && seen.add(id)) rawContenders.add(id);
            }
        }
        List<UUID> elim = battle == null || battle.eliminationOrder() == null ? List.of() : battle.eliminationOrder();
        if (rawContenders.isEmpty()) {
            for (UUID id : elim) {
                if (id != null && seen.add(id)) rawContenders.add(id);
            }
        }

        UUID resolvedWinnerId = null;
        List<UUID> losers = new ArrayList<>();
        if (!elim.isEmpty()) {
            resolvedWinnerId = elim.get(elim.size() - 1);
            Set<UUID> loserSet = new HashSet<>();
            for (int i = 0; i < elim.size() - 1; i++) {
                UUID id = elim.get(i);
                if (id != null && !id.equals(resolvedWinnerId) && loserSet.add(id)) {
                    losers.add(id);
                }
            }
            for (UUID id : rawContenders) {
                if (!id.equals(resolvedWinnerId) && loserSet.add(id)) {
                    losers.add(id);
                }
            }
        } else if (!rawContenders.isEmpty()) {
            resolvedWinnerId = rawContenders.get(0);
            for (int i = 1; i < rawContenders.size(); i++) {
                losers.add(rawContenders.get(i));
            }
        }

        int n = rawContenders.size();
        float baseOffset = (float) (rng.nextDouble() * Math.PI * 2.0);
        List<ContenderPlan> plans = new ArrayList<>(n);
        Map<UUID, ContenderPlan> planById = new HashMap<>();
        String resolvedWinnerName = "";
        for (int i = 0; i < n; i++) {
            UUID id = rawContenders.get(i);
            ParticipantView pv = partMap.get(id);
            String name = pv != null && !pv.name().isEmpty() ? pv.name() : "Koma-" + (i + 1);
            String mvp = pv == null ? "" : pv.mvpLabel();
            int colorIdx = pv != null ? pv.colorIndex() : i;
            float baseAngle = baseOffset + (float) (2.0 * Math.PI * i / Math.max(1, n));
            float spinDir = (i % 2 == 0) ? 1.0f : -1.0f;
            float omega = 21.0f + (float) (rng.nextDouble() * 7.0);
            boolean isWinner = id.equals(resolvedWinnerId);
            if (isWinner) resolvedWinnerName = name;
            ContenderPlan cp = new ContenderPlan(id, name, mvp, colorIdx, baseAngle, spinDir, omega, isWinner);
            plans.add(cp);
            planById.put(id, cp);
        }

        List<ClashEvent> clashes = new ArrayList<>();
        if (n == 1) {
            float[] soloUs = {0.30f, 0.50f, 0.70f};
            for (float u : soloUs) {
                double ang = rng.nextDouble() * Math.PI * 2.0;
                float r = 0.14f + (float) rng.nextDouble() * 0.22f;
                clashes.add(new ClashEvent(durSec * u, (float) Math.cos(ang) * r, (float) Math.sin(ang) * r, 0.85f, null));
            }
        } else if (n >= 2) {
            float[] skirmishUs = n == 2 ? new float[] {0.30f, 0.50f} : new float[] {0.26f, 0.39f};
            for (float u : skirmishUs) {
                double ang = rng.nextDouble() * Math.PI * 2.0;
                float r = 0.05f + (float) rng.nextDouble() * 0.22f;
                clashes.add(new ClashEvent(durSec * u, (float) Math.cos(ang) * r, (float) Math.sin(ang) * r, 0.90f, null));
            }
            int loserCount = losers.size();
            for (int k = 0; k < loserCount; k++) {
                float uKo = (n == 2 && loserCount == 1)
                        ? 0.72f
                        : (0.48f + 0.28f * ((k + 1.0f) / Math.max(1, n - 1)));
                uKo = Math.min(0.77f, Math.max(0.48f, uKo));
                double ang = rng.nextDouble() * Math.PI * 2.0;
                float r = 0.08f + (float) rng.nextDouble() * 0.24f;
                clashes.add(new ClashEvent(durSec * uKo, (float) Math.cos(ang) * r, (float) Math.sin(ang) * r, 1.25f, losers.get(k)));
            }
        }

        // Build waypoints and spark bursts per clash
        for (ContenderPlan cp : plans) {
            float lx = (float) Math.cos(cp.baseAngle + 2.4f) * 0.55f;
            float ly = (float) Math.sin(cp.baseAngle + 2.4f) * 0.55f;
            cp.waypoints.add(new Waypoint(tLaunchEnd, lx, ly, cp.spinDir * 0.16f));
        }

        List<List<SparkSpec>> sparkLists = new ArrayList<>(clashes.size());
        for (int ci = 0; ci < clashes.size(); ci++) {
            ClashEvent c = clashes.get(ci);
            int sparkCount = c.knockedOutPlayerId() != null ? 46 : 38;
            List<SparkSpec> sparks = new ArrayList<>(sparkCount);
            for (int s = 0; s < sparkCount; s++) {
                double a = rng.nextDouble() * Math.PI * 2.0;
                float spd = (0.78f + (float) rng.nextDouble() * 1.48f) * c.intensity();
                sparks.add(new SparkSpec(
                        (float) Math.cos(a) * spd,
                        (float) Math.sin(a) * spd,
                        1.6f + (float) rng.nextDouble() * 1.7f,
                        SPARK_COLORS[s % SPARK_COLORS.length],
                        0.40f + (float) rng.nextDouble() * 0.30f));
            }
            sparkLists.add(List.copyOf(sparks));

            List<ContenderPlan> active = new ArrayList<>();
            for (ContenderPlan cp : plans) {
                if (c.timeSec() <= cp.koTimeSec) active.add(cp);
            }
            ContenderPlan primaryA = null;
            ContenderPlan primaryB = null;
            if (c.knockedOutPlayerId() != null) {
                primaryA = planById.get(c.knockedOutPlayerId());
                primaryB = planById.get(resolvedWinnerId);
                if (primaryB == null || primaryB == primaryA) {
                    for (ContenderPlan cp : active) {
                        if (cp != primaryA) { primaryB = cp; break; }
                    }
                }
            } else if (active.size() >= 2) {
                primaryA = active.get(ci % active.size());
                primaryB = active.get((ci + 1) % active.size());
            } else if (active.size() == 1) {
                primaryA = active.get(0);
            }

            double hitAng = rng.nextDouble() * Math.PI * 2.0;
            float nx = (float) Math.cos(hitAng);
            float ny = (float) Math.sin(hitAng);
            float halfSep = MIN_ACTIVE_SEPARATION * 0.5f;
            for (ContenderPlan cp : active) {
                if (cp == primaryA) {
                    float wx = c.x() + nx * halfSep;
                    float wy = c.y() + ny * halfSep;
                    cp.waypoints.add(new Waypoint(c.timeSec(), wx, wy, cp.spinDir * 0.22f));
                    if (c.knockedOutPlayerId() != null && cp.playerId.equals(c.knockedOutPlayerId())) {
                        cp.koTimeSec = c.timeSec();
                        cp.koX = wx;
                        cp.koY = wy;
                        float len = (float) Math.hypot(wx, wy);
                        cp.koDirX = len > 0.05f ? wx / len : nx;
                        cp.koDirY = len > 0.05f ? wy / len : ny;
                    }
                } else if (cp == primaryB) {
                    cp.waypoints.add(new Waypoint(c.timeSec(), c.x() - nx * halfSep, c.y() - ny * halfSep, cp.spinDir * 0.22f));
                } else {
                    double oa = rng.nextDouble() * Math.PI * 2.0;
                    float or = 0.52f + (float) rng.nextDouble() * 0.28f;
                    cp.waypoints.add(new Waypoint(c.timeSec(), (float) Math.cos(oa) * or, (float) Math.sin(oa) * or, cp.spinDir * 0.18f));
                }
            }
        }

        for (ContenderPlan cp : plans) {
            if (cp.isWinner) {
                double va = rng.nextDouble() * Math.PI * 2.0;
                cp.waypoints.add(new Waypoint(tVictoryStart, (float) Math.cos(va) * 0.30f, (float) Math.sin(va) * 0.30f, cp.spinDir * 0.15f));
            }
        }

        List<ConfettiSpec> confetti = new ArrayList<>(72);
        for (int i = 0; i < 72; i++) {
            float a = (float) ((2.0 * Math.PI * i) / 72.0 + (rng.nextDouble() - 0.5) * 0.14);
            float r0 = 0.36f + (float) rng.nextDouble() * 0.34f;
            float vr = 0.14f + (float) rng.nextDouble() * 0.18f;
            float swirl = (i % 2 == 0 ? 1.0f : -1.0f) * (0.6f + (float) rng.nextDouble() * 0.9f);
            confetti.add(new ConfettiSpec(
                    a,
                    r0,
                    vr,
                    swirl,
                    2.2f + (float) rng.nextDouble() * 1.8f,
                    CONFETTI_COLORS[i % CONFETTI_COLORS.length],
                    (float) (rng.nextDouble() * Math.PI * 2.0)));
        }

        return new KomaPhysicsEngine(
                durSec, tLaunchEnd, tVictoryStart, resolvedWinnerId, resolvedWinnerName,
                List.copyOf(plans), List.copyOf(clashes), List.copyOf(sparkLists), List.copyOf(confetti));
    }
    public float durationSec() {
        return durSec;
    }

    public List<ClashEvent> clashes() {
        return clashes;
    }

    public List<SoundCue> drainSoundCues(float prevSec, float curSec) {
        if (curSec <= prevSec) {
            return List.of();
        }
        List<SoundCue> cues = new ArrayList<>();
        for (ClashEvent c : clashes) {
            if (prevSec < c.timeSec() && c.timeSec() <= curSec) {
                cues.add(c.knockedOutPlayerId() != null ? SoundCue.KNOCKOUT : SoundCue.CLASH);
            }
        }
        if (prevSec < tVictoryStart && tVictoryStart <= curSec) {
            cues.add(SoundCue.VICTORY);
        }
        return List.copyOf(cues);
    }

    public FrameState sample(float elapsedSec, boolean reduceMotion) {
        float rawT = Math.max(0.0f, elapsedSec);
        float clampedT = Math.min(rawT, durSec);
        float u = Math.max(0.0f, Math.min(1.0f, rawT / durSec));
        float motionT = applyHitstop(clampedT, reduceMotion);

        String subPhase;
        if (u < 0.22f) {
            subPhase = "LAUNCH";
        } else if (u >= 0.80f) {
            subPhase = "VICTORY";
        } else if (isInKnockoutWindow(rawT)) {
            subPhase = "KNOCKOUT";
        } else {
            subPhase = "CLASH";
        }

        float shakeX = 0.0f;
        float shakeY = 0.0f;
        if (!reduceMotion) {
            for (ClashEvent c : clashes) {
                float age = rawT - c.timeSec();
                if (age >= 0.0f && age < 0.34f) {
                    float decay = 1.0f - age / 0.34f;
                    float amp = decay * decay * 5.2f * c.intensity();
                    shakeX += (float) Math.sin(age * 95.0) * amp;
                    shakeY += (float) Math.cos(age * 79.0) * amp * 0.8f;
                }
            }
        }

        List<TopPose> tops = new ArrayList<>(contenders.size());
        float[][] curPos = sampleSeparatedPositions(motionT, rawT);
        int trailSteps = reduceMotion ? 4 : TRAIL_POINTS;
        float[][][] trailPos = new float[trailSteps][][];
        for (int k = 1; k <= trailSteps; k++) {
            float dt = k * TRAIL_DT_SEC;
            trailPos[k - 1] = sampleSeparatedPositions(Math.max(0.0f, motionT - dt), Math.max(0.0f, rawT - dt));
        }
        for (int i = 0; i < contenders.size(); i++) {
            tops.add(sampleTop(contenders.get(i), i, curPos, trailPos, motionT, rawT, u, reduceMotion));
        }

        List<Particle> particles = new ArrayList<>();
        for (int ci = 0; ci < clashes.size(); ci++) {
            ClashEvent c = clashes.get(ci);
            float age = rawT - c.timeSec();
            if (age >= 0.0f && age < 0.75f) {
                for (SparkSpec sp : clashSparks.get(ci)) {
                    if (age < sp.maxLifeSec()) {
                        float px = c.x() + sp.vx() * age;
                        float py = c.y() + sp.vy() * age + 0.30f * age * age;
                        float pa = Math.max(0.0f, 1.0f - age / sp.maxLifeSec());
                        particles.add(new Particle(px, py, sp.size(), sp.argb(), pa, false));
                    }
                }
            }
        }
        if (rawT >= tVictoryStart) {
            float vAge = rawT - tVictoryStart;
            for (ConfettiSpec cf : victoryConfetti) {
                float life = 1.6f;
                float loopAge = Math.min(vAge, life);
                if (vAge < life) {
                    float r = Math.min(0.94f, Math.max(0.34f, cf.r0() + cf.vr() * loopAge));
                    float ang = cf.angle() + cf.swirl() * loopAge;
                    float px = (float) Math.cos(ang) * r;
                    float py = (float) Math.sin(ang) * r;
                    float pa = Math.max(0.0f, Math.min(1.0f, (life - loopAge) * 1.8f));
                    particles.add(new Particle(px, py, cf.size(), cf.argb(), pa, true));
                }
            }
        }

        List<Shockwave> shockwaves = new ArrayList<>();
        for (ClashEvent c : clashes) {
            float age = rawT - c.timeSec();
            if (age >= 0.0f && age < 0.48f) {
                float p = age / 0.48f;
                int innerArgb = c.knockedOutPlayerId() != null ? 0xFFFF822E : 0xFFFFD15C;
                shockwaves.add(new Shockwave(c.x(), c.y(), 0.06f + p * 0.72f * c.intensity(), 1.0f - p, innerArgb));
                shockwaves.add(new Shockwave(c.x(), c.y(), 0.14f + p * 0.96f * c.intensity(), (1.0f - p) * 0.90f, 0xFFFFF8E6));
            }
        }
        if (rawT >= tVictoryStart) {
            float vAge = rawT - tVictoryStart;
            float pulse = (vAge * 1.4f) % 1.0f;
            shockwaves.add(new Shockwave(0.0f, 0.0f, 0.12f + pulse * 0.78f, (1.0f - pulse) * 0.85f, 0xFFE0A838));
        }

        String callout = resolveCallout(rawT, u);
        boolean bannerVisible = u >= 0.80f && winnerId != null;
        return new FrameState(
                subPhase, u, shakeX, shakeY, bannerVisible,
                List.copyOf(tops), List.copyOf(particles), List.copyOf(shockwaves),
                callout, winnerId, winnerName);
    }
    private float applyHitstop(float t, boolean reduceMotion) {
        if (reduceMotion) {
            return t;
        }
        for (ClashEvent c : clashes) {
            float dt = t - c.timeSec();
            if (dt >= 0.0f && dt < HITSTOP_FREEZE_SEC + HITSTOP_CATCHUP_SEC) {
                if (dt < HITSTOP_FREEZE_SEC) {
                    return c.timeSec();
                }
                float catchup = (dt - HITSTOP_FREEZE_SEC) / HITSTOP_CATCHUP_SEC;
                return c.timeSec() + catchup * (HITSTOP_FREEZE_SEC + HITSTOP_CATCHUP_SEC);
            }
        }
        return t;
    }

    private boolean isInKnockoutWindow(float rawT) {
        for (ClashEvent c : clashes) {
            if (c.knockedOutPlayerId() != null) {
                float age = rawT - c.timeSec();
                if (age >= 0.0f && age <= KO_FADE_SEC) {
                    return true;
                }
            }
        }
        return false;
    }

    private String resolveCallout(float rawT, float u) {
        if (u >= 0.80f && !winnerName.isEmpty()) {
            return "★ 勝利！ " + winnerName + " ★";
        }
        ClashEvent latestKo = null;
        ClashEvent latestClash = null;
        for (ClashEvent c : clashes) {
            float age = rawT - c.timeSec();
            if (age >= 0.0f) {
                if (c.knockedOutPlayerId() != null && age <= KO_FADE_SEC) {
                    latestKo = c;
                } else if (age <= 0.42f) {
                    latestClash = c;
                }
            }
        }
        if (latestKo != null) {
            for (ContenderPlan cp : contenders) {
                if (cp.playerId.equals(latestKo.knockedOutPlayerId())) {
                    return "✖ " + cp.name + " 弾き飛ばされた！";
                }
            }
        }
        if (latestClash != null) {
            return "⚔ 激突！";
        }
        return "";
    }

    private TopPose sampleTop(
            ContenderPlan cp,
            int index,
            float[][] curPos,
            float[][][] trailPos,
            float motionT,
            float rawT,
            float u,
            boolean reduceMotion) {
        boolean knockedOut = !cp.isWinner && rawT >= cp.koTimeSec;
        float x = curPos[index][0];
        float y = curPos[index][1];
        float alpha = 1.0f;
        float wobble = 0.05f;
        float scale = 1.0f;
        float spinSpeed = cp.baseOmega * cp.spinDir;

        if (motionT < tLaunchEnd * 0.28f) {
            float drop = motionT / Math.max(0.01f, tLaunchEnd * 0.28f);
            scale = 1.24f - 0.24f * drop;
        }
        if (knockedOut) {
            float dtKo = Math.max(0.0f, rawT - cp.koTimeSec);
            float fadeP = Math.min(1.0f, dtKo / KO_FADE_SEC);
            alpha = 1.0f - fadeP;
            wobble = Math.min(0.90f, 0.16f + fadeP * 0.74f);
            spinSpeed *= (1.0f - fadeP * 0.80f);
            scale = 1.0f - 0.15f * fadeP;
        } else if (cp.isWinner && u >= 0.80f) {
            float vp = Math.min(1.0f, (u - 0.80f) / 0.12f);
            scale = 1.0f + 0.08f * vp;
            wobble = 0.02f;
        }

        float omegaMag = reduceMotion ? Math.min(8.0f, Math.abs(spinSpeed)) : Math.abs(spinSpeed);
        float angleRad = cp.baseAngle + cp.spinDir * omegaMag * (knockedOut ? cp.koTimeSec + (rawT - cp.koTimeSec) * 0.35f : motionT);

        List<TrailPoint> trail = new ArrayList<>(trailPos.length);
        if (alpha > 0.06f && motionT > 0.02f) {
            int steps = trailPos.length;
            for (int k = 1; k <= steps; k++) {
                float[] pxy = trailPos[k - 1][index];
                float ta = alpha * (1.0f - (float) k / (steps + 1)) * 0.72f;
                trail.add(new TrailPoint(pxy[0], pxy[1], ta));
            }
        }

        return new TopPose(
                cp.playerId,
                cp.name,
                cp.mvpLabel,
                cp.colorIndex,
                x,
                y,
                angleRad,
                spinSpeed,
                wobble,
                scale,
                alpha,
                knockedOut,
                cp.isWinner && u >= 0.80f,
                List.copyOf(trail));
    }

    private float[][] sampleSeparatedPositions(float motionT, float rawT) {
        int n = contenders.size();
        float[][] pos = new float[n][2];
        boolean[] active = new boolean[n];
        int activeCount = 0;
        for (int i = 0; i < n; i++) {
            ContenderPlan cp = contenders.get(i);
            boolean knockedOut = !cp.isWinner && rawT >= cp.koTimeSec;
            float[] xy = samplePosition(cp, knockedOut ? rawT : motionT);
            pos[i][0] = xy[0];
            pos[i][1] = xy[1];
            active[i] = !knockedOut;
            if (!knockedOut) {
                activeCount++;
            }
        }
        if (activeCount >= 2) {
            enforceActiveSeparation(pos, active, n);
        }
        return pos;
    }

    private static void enforceActiveSeparation(float[][] pos, boolean[] active, int n) {
        for (int pass = 0; pass < 10; pass++) {
            for (int i = 0; i < n; i++) {
                if (!active[i]) continue;
                for (int j = i + 1; j < n; j++) {
                    if (!active[j]) continue;
                    float dx = pos[j][0] - pos[i][0];
                    float dy = pos[j][1] - pos[i][1];
                    float dist = (float) Math.hypot(dx, dy);
                    if (dist < MIN_ACTIVE_SEPARATION) {
                        float ux;
                        float uy;
                        if (dist > 1e-4f) {
                            ux = dx / dist;
                            uy = dy / dist;
                        } else {
                            float ang = 0.7f * (i + 1) + 1.3f * (j + 1);
                            ux = (float) Math.cos(ang);
                            uy = (float) Math.sin(ang);
                        }
                        float push = (MIN_ACTIVE_SEPARATION - dist) * 0.5f + 0.001f;
                        pos[i][0] -= ux * push;
                        pos[i][1] -= uy * push;
                        pos[j][0] += ux * push;
                        pos[j][1] += uy * push;
                        clampToRadius(pos[i], MAX_ACTIVE_RADIUS);
                        clampToRadius(pos[j], MAX_ACTIVE_RADIUS);
                    }
                }
            }
        }
    }

    private static void clampToRadius(float[] xy, float maxR) {
        float r = (float) Math.hypot(xy[0], xy[1]);
        if (r > maxR && r > 1e-6f) {
            float s = maxR / r;
            xy[0] *= s;
            xy[1] *= s;
        }
    }

    private float[] samplePosition(ContenderPlan cp, float t) {
        if (t <= tLaunchEnd) {
            float p = Math.max(0.0f, Math.min(1.0f, t / Math.max(0.01f, tLaunchEnd)));
            float smooth = p * p * (3.0f - 2.0f * p);
            float r = 0.86f + (0.55f - 0.86f) * smooth;
            float theta = cp.baseAngle + 2.4f * smooth;
            return new float[] {(float) Math.cos(theta) * r, (float) Math.sin(theta) * r};
        }
        if (!cp.isWinner && t >= cp.koTimeSec) {
            float dtKo = t - cp.koTimeSec;
            float dist = dtKo * 2.85f;
            float perpX = -cp.koDirY;
            float perpY = cp.koDirX;
            float curve = (float) Math.sin(dtKo * 7.5f) * 0.08f;
            return new float[] {
                cp.koX + cp.koDirX * dist + perpX * curve,
                cp.koY + cp.koDirY * dist + perpY * curve
            };
        }
        if (cp.isWinner && t >= tVictoryStart) {
            Waypoint last = cp.waypoints.get(cp.waypoints.size() - 1);
            float settleDur = Math.max(0.15f, (durSec - tVictoryStart) * 0.55f);
            float vp = Math.min(1.0f, (t - tVictoryStart) / settleDur);
            float inv = 1.0f - vp;
            float spiral = inv * inv;
            float ang = (float) Math.atan2(last.y(), last.x()) + vp * 3.8f;
            float r0 = (float) Math.hypot(last.x(), last.y());
            return new float[] {(float) Math.cos(ang) * r0 * spiral, (float) Math.sin(ang) * r0 * spiral};
        }
        List<Waypoint> wps = cp.waypoints;
        Waypoint prev = wps.get(0);
        for (int i = 1; i < wps.size(); i++) {
            Waypoint next = wps.get(i);
            if (t <= next.timeSec() || i == wps.size() - 1) {
                float span = Math.max(0.01f, next.timeSec() - prev.timeSec());
                float p = Math.max(0.0f, Math.min(1.0f, (t - prev.timeSec()) / span));
                float eased = p < 0.35f
                        ? (float) Math.pow(p / 0.35f, 0.72) * 0.35f
                        : 0.35f + (p - 0.35f);
                float dx = next.x() - prev.x();
                float dy = next.y() - prev.y();
                float arc = (float) Math.sin(Math.PI * p) * next.swirl();
                float x = prev.x() + dx * eased - dy * arc;
                float y = prev.y() + dy * eased + dx * arc;
                float rad = (float) Math.hypot(x, y);
                if (rad > 0.86f) {
                    float clampScale = 0.86f / rad;
                    x *= clampScale;
                    y *= clampScale;
                }
                return new float[] {x, y};
            }
            prev = next;
        }
        return new float[] {prev.x(), prev.y()};
    }
}
