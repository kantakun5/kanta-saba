package dev.fugu.companion.client.combat.motion;

import dev.fugu.companion.client.combat.CombatActorMotionCodec;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.HitboxEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Concurrent 60fps+ {@link MotionTimeline} playback tracker keyed by actor {@link UUID}.
 *
 * <p>Supports hitstop freeze frames with subtle horizontal jitter, cutin {@code timeScale},
 * automatic blend-out across the final {@value #BLEND_OUT_FRAMES} frames, and bounded eviction.
 */
public final class ActorMotionManager {
    public static final int MAX_CONCURRENT_ACTORS = 64;
    public static final double BLEND_OUT_FRAMES = 4.0;
    public static final double RELEASE_SNAP_FRAMES = 4.5;
    public static final double RELEASE_SNAP_MAX_MULT = 1.24;
    private static final double HITSTOP_FPS = 60.0;
    private static final float HITSTOP_JITTER_AMPLITUDE = 0.045f;
    private static final int MAX_SUBSTEPS = 10_000;

    public record ActorSample(
            MotionTimeline clip,
            EvaluatedFrame frame,
            double currentFrame,
            float blendWeight,
            boolean inHitstop,
            float hitstopJitterX,
            List<Vec3f> targetPoints) {
        public ActorSample {
            targetPoints = sanitizeTargetPoints(targetPoints);
        }

        public ActorSample(
                MotionTimeline clip,
                EvaluatedFrame frame,
                double currentFrame,
                float blendWeight,
                boolean inHitstop,
                float hitstopJitterX) {
            this(clip, frame, currentFrame, blendWeight, inHitstop, hitstopJitterX, List.of());
        }
    }

    private static final class ActorState {
        final MotionTimeline clip;
        final float speed;
        final int packetHitstopFrames;
        final List<Vec3f> targetPoints;
        final EvaluatedFrame fromPose;
        final double blendInFrames;
        final double startFrame;
        final Set<Integer> triggeredHitboxes = new HashSet<>();
        long lastStepNanos;
        double currentFrame;
        double remainingHitstopSeconds;
        double initialHitstopSeconds;
        double releaseSnapRemainingFrames;
        boolean checkedFrameZeroHitbox;

        ActorState(
                MotionTimeline clip,
                float speed,
                int packetHitstopFrames,
                List<Vec3f> targetPoints,
                long nowNanos,
                EvaluatedFrame fromPose,
                double blendInFrames,
                double startFrame) {
            this.clip = clip;
            this.speed = speed;
            this.packetHitstopFrames = packetHitstopFrames;
            this.targetPoints = sanitizeTargetPoints(targetPoints);
            this.lastStepNanos = nowNanos;
            this.fromPose = fromPose;
            this.blendInFrames = Math.max(0.0, blendInFrames);
            this.startFrame = Math.max(0.0, startFrame);
            this.currentFrame = this.startFrame;
        }
    }

    private final LongSupplier nanoClock;
    private final Map<UUID, ActorState> actors = new LinkedHashMap<>();

    public ActorMotionManager() {
        this(System::nanoTime);
    }

    public ActorMotionManager(LongSupplier nanoClock) {
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
    }

    public synchronized void play(
            UUID actorId, MotionTimeline clip, float speed, int hitstopFrames) {
        play(actorId, clip, speed, hitstopFrames, List.of());
    }

    public synchronized void play(
            UUID actorId,
            MotionTimeline clip,
            float speed,
            int hitstopFrames,
            List<Vec3f> targetPoints) {
        play(actorId, clip, speed, hitstopFrames, targetPoints, null, false);
    }

    public synchronized void play(
            UUID actorId,
            MotionTimeline clip,
            float speed,
            int hitstopFrames,
            List<Vec3f> targetPoints,
            EvaluatedFrame fromPose,
            boolean comboFollowUp) {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(clip, "clip");

        long now = nanoClock.getAsLong();
        EvaluatedFrame effectiveFromPose = fromPose;
        boolean effectiveCombo = comboFollowUp;
        if (actors.containsKey(actorId)) {
            ActorState prev = actors.remove(actorId);
            if (prev != null && advanceState(prev, now)) {
                effectiveCombo = effectiveCombo
                        || MotionPoseBlender.isComboFollowUp(prev.clip.id(), clip.id());
                if (effectiveFromPose == null) {
                    effectiveFromPose = evaluateStateFrame(prev);
                }
            }
        } else if (actors.size() >= MAX_CONCURRENT_ACTORS) {
            pruneExpiredInternal(now);
            while (actors.size() >= MAX_CONCURRENT_ACTORS) {
                Iterator<UUID> it = actors.keySet().iterator();
                if (!it.hasNext()) {
                    break;
                }
                it.next();
                it.remove();
            }
        }

        double startFrame = effectiveCombo ? MotionPoseBlender.comboEntryStartFrame(clip) : 0.0;
        if (startFrame >= clip.totalFrames()) {
            startFrame = 0.0;
        }
        double blendInFrames =
                effectiveFromPose != null
                        ? (effectiveCombo
                                ? MotionPoseBlender.COMBO_BLEND_IN_FRAMES
                                : MotionPoseBlender.DEFAULT_BLEND_IN_FRAMES)
                        : 0.0;
        float clampedSpeed = CombatActorMotionCodec.clampSpeed(speed);
        int clampedHitstop = CombatActorMotionCodec.clampHitstopFrames(hitstopFrames);
        ActorState state =
                new ActorState(
                        clip,
                        clampedSpeed,
                        clampedHitstop,
                        targetPoints,
                        now,
                        effectiveFromPose,
                        blendInFrames,
                        startFrame);
        maybeTriggerFrameZeroHitbox(state);
        actors.put(actorId, state);
    }

    public synchronized void triggerHitstop(UUID actorId, int hitstopFrames) {
        if (actorId == null) {
            return;
        }
        ActorState state = actors.get(actorId);
        if (state == null) {
            return;
        }
        long now = nanoClock.getAsLong();
        if (!advanceState(state, now)) {
            actors.remove(actorId);
            return;
        }
        int clamped = CombatActorMotionCodec.clampHitstopFrames(hitstopFrames);
        if (clamped > 0) {
            double freezeSec = clamped / HITSTOP_FPS;
            if (freezeSec > state.remainingHitstopSeconds) {
                state.remainingHitstopSeconds = freezeSec;
                state.initialHitstopSeconds = Math.max(state.initialHitstopSeconds, freezeSec);
            }
        }
    }

    public synchronized void stop(UUID actorId) {
        if (actorId != null) {
            actors.remove(actorId);
        }
    }

    public synchronized void clear() {
        actors.clear();
    }

    public synchronized void pruneExpired(long nowNanos) {
        pruneExpiredInternal(nowNanos);
    }

    public synchronized Optional<ActorSample> sample(UUID actorId) {
        if (actorId == null) {
            return Optional.empty();
        }
        ActorState state = actors.get(actorId);
        if (state == null) {
            return Optional.empty();
        }
        long now = nanoClock.getAsLong();
        if (!advanceState(state, now)) {
            actors.remove(actorId);
            return Optional.empty();
        }
        EvaluatedFrame evaluated = evaluateStateFrame(state);
        float blendWeight = computeBlendWeight(state.clip.totalFrames(), state.currentFrame);
        boolean inHitstop = state.remainingHitstopSeconds > 0.0;
        float jitterX =
                inHitstop
                        ? computeHitstopJitterX(
                                now, state.remainingHitstopSeconds, state.initialHitstopSeconds)
                        : 0.0f;
        return Optional.of(
                new ActorSample(
                        state.clip,
                        evaluated,
                        state.currentFrame,
                        blendWeight,
                        inHitstop,
                        jitterX,
                        state.targetPoints));
    }

    /**
     * Estimates remaining milliseconds until post-hitbox recovery for {@code actorId}, or
     * {@code Optional.of(0L)} when already in recovery, or {@code Optional.empty()} if not playing.
     */
    public synchronized Optional<Long> estimateRemainingActiveMs(UUID actorId) {
        if (actorId == null) {
            return Optional.empty();
        }
        ActorState state = actors.get(actorId);
        if (state == null) {
            return Optional.empty();
        }
        long now = nanoClock.getAsLong();
        if (!advanceState(state, now)) {
            actors.remove(actorId);
            return Optional.empty();
        }
        List<HitboxEvent> hitboxes = state.clip.hitboxes();
        if (hitboxes.isEmpty()) {
            return Optional.of(0L);
        }
        double activeEndFrame = 0.0;
        for (HitboxEvent hb : hitboxes) {
            if (Double.isFinite(hb.endFrame())) {
                activeEndFrame = Math.max(activeEndFrame, hb.endFrame());
            }
        }
        double remainingFrames = Math.max(0.0, activeEndFrame - state.currentFrame);
        if (remainingFrames <= 0.0 && state.remainingHitstopSeconds <= 0.0) {
            return Optional.of(0L);
        }
        double fps = state.clip.fps() > 0 ? state.clip.fps() : MotionTimeline.DEFAULT_FPS;
        double rate = Math.max(1e-6, fps * state.speed);
        double remainingSec = state.remainingHitstopSeconds + (remainingFrames / rate);
        return Optional.of(Math.max(0L, Math.round(remainingSec * 1000.0)));
    }

    public synchronized int activeActorCount() {
        return actors.size();
    }

    public synchronized Set<UUID> activeActorIds() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(actors.keySet()));
    }

    private void pruneExpiredInternal(long nowNanos) {
        Iterator<Map.Entry<UUID, ActorState>> it = actors.entrySet().iterator();
        while (it.hasNext()) {
            ActorState state = it.next().getValue();
            if (!advanceState(state, nowNanos)) {
                it.remove();
            }
        }
    }

    private boolean advanceState(ActorState state, long nowNanos) {
        double totalFrames = state.clip.totalFrames();
        if (state.currentFrame >= totalFrames && state.remainingHitstopSeconds <= 0.0) {
            return false;
        }

        double dtSeconds = (nowNanos - state.lastStepNanos) / 1_000_000_000.0;
        if (!Double.isFinite(dtSeconds) || dtSeconds <= 0.0) {
            state.lastStepNanos = Math.max(state.lastStepNanos, nowNanos);
            return state.currentFrame < totalFrames || state.remainingHitstopSeconds > 0.0;
        }
        state.lastStepNanos = nowNanos;

        double fps = state.clip.fps() > 0 ? state.clip.fps() : MotionTimeline.DEFAULT_FPS;
        double maxStepSeconds = 1.0 / (fps * 2.0);
        double remainingDt = dtSeconds;
        int steps = 0;

        while (remainingDt > 1e-9 && steps < MAX_SUBSTEPS) {
            steps++;
            double stepDt = Math.min(remainingDt, maxStepSeconds);
            remainingDt -= stepDt;

            if (state.remainingHitstopSeconds > 0.0) {
                double consumed = Math.min(state.remainingHitstopSeconds, stepDt);
                state.remainingHitstopSeconds -= consumed;
                stepDt -= consumed;
                if (state.remainingHitstopSeconds <= 1e-9) {
                    state.remainingHitstopSeconds = 0.0;
                    state.initialHitstopSeconds = 0.0;
                    state.releaseSnapRemainingFrames = RELEASE_SNAP_FRAMES;
                }
                if (stepDt <= 1e-9) {
                    continue;
                }
            }

            double snapMult = 1.0;
            if (state.releaseSnapRemainingFrames > 0.0) {
                snapMult =
                        1.0
                                + (RELEASE_SNAP_MAX_MULT - 1.0)
                                        * (state.releaseSnapRemainingFrames / RELEASE_SNAP_FRAMES);
            }
            double timeScale = activeTimeScale(state.clip, state.currentFrame);
            double rate = fps * state.speed * timeScale * snapMult;
            double prevFrame = state.currentFrame;
            double deltaFrames = stepDt * rate;
            double nextFrame = prevFrame + deltaFrames;

            if (state.packetHitstopFrames > 0) {
                int hitIdx = findCrossedHitboxIndex(state, prevFrame, nextFrame);
                if (hitIdx >= 0) {
                    HitboxEvent hb = state.clip.hitboxes().get(hitIdx);
                    state.triggeredHitboxes.add(hitIdx);
                    double impactFrame = Math.max(prevFrame, hb.startFrame());
                    double usedDt = rate > 0.0 ? (impactFrame - prevFrame) / rate : 0.0;
                    double leftoverDt = Math.max(0.0, stepDt - usedDt);
                    if (state.releaseSnapRemainingFrames > 0.0) {
                        state.releaseSnapRemainingFrames =
                                Math.max(0.0, state.releaseSnapRemainingFrames - (impactFrame - prevFrame));
                    }
                    state.currentFrame = impactFrame;
                    int freezeFrames = resolveHitboxFreezeFrames(state, hb);
                    double fullFreezeSec = freezeFrames / HITSTOP_FPS;
                    double remFreezeSec = Math.max(0.0, fullFreezeSec - leftoverDt);
                    state.remainingHitstopSeconds = remFreezeSec;
                    if (remFreezeSec > 1e-9) {
                        state.initialHitstopSeconds = fullFreezeSec;
                    } else {
                        state.remainingHitstopSeconds = 0.0;
                        state.initialHitstopSeconds = 0.0;
                        state.releaseSnapRemainingFrames = RELEASE_SNAP_FRAMES;
                    }
                    if (state.currentFrame >= totalFrames && state.remainingHitstopSeconds <= 0.0) {
                        return false;
                    }
                    continue;
                }
            }

            state.currentFrame = nextFrame;
            if (state.releaseSnapRemainingFrames > 0.0) {
                state.releaseSnapRemainingFrames =
                        Math.max(0.0, state.releaseSnapRemainingFrames - deltaFrames);
            }
            if (state.currentFrame >= totalFrames) {
                state.currentFrame = totalFrames;
                return false;
            }
        }

        return state.currentFrame < totalFrames || state.remainingHitstopSeconds > 0.0;
    }

    private static void maybeTriggerFrameZeroHitbox(ActorState state) {
        if (state.checkedFrameZeroHitbox || state.packetHitstopFrames <= 0) {
            return;
        }
        state.checkedFrameZeroHitbox = true;
        List<HitboxEvent> hitboxes = state.clip.hitboxes();
        for (int i = 0; i < hitboxes.size(); i++) {
            HitboxEvent hb = hitboxes.get(i);
            if (hb.hitstopFrames() > 0 && hb.startFrame() <= 0.0) {
                state.triggeredHitboxes.add(i);
                int freezeFrames = resolveHitboxFreezeFrames(state, hb);
                double freezeSec = freezeFrames / HITSTOP_FPS;
                if (freezeSec > state.remainingHitstopSeconds) {
                    state.remainingHitstopSeconds = freezeSec;
                    state.initialHitstopSeconds = Math.max(state.initialHitstopSeconds, freezeSec);
                }
                break;
            }
        }
    }

    private static int resolveHitboxFreezeFrames(ActorState state, HitboxEvent hb) {
        int packet = CombatActorMotionCodec.clampHitstopFrames(state.packetHitstopFrames);
        int hbFrames = CombatActorMotionCodec.clampHitstopFrames(hb.hitstopFrames());
        if (packet > 0) {
            int maxClipHitstop = maxClipHitstopFrames(state.clip);
            if (maxClipHitstop > 0 && hbFrames > 0 && hbFrames < maxClipHitstop) {
                return Math.max(
                        1,
                        Math.min(
                                CombatActorMotionCodec.MAX_HITSTOP_FRAMES,
                                (int) Math.round(packet * (hbFrames / (double) maxClipHitstop))));
            }
            return Math.max(1, Math.min(CombatActorMotionCodec.MAX_HITSTOP_FRAMES, packet));
        }
        return hbFrames;
    }

    private static int maxClipHitstopFrames(MotionTimeline clip) {
        int max = 0;
        for (HitboxEvent ev : clip.hitboxes()) {
            int frames = CombatActorMotionCodec.clampHitstopFrames(ev.hitstopFrames());
            if (frames > max) {
                max = frames;
            }
        }
        return max;
    }

    private static int findCrossedHitboxIndex(ActorState state, double prevFrame, double nextFrame) {
        List<HitboxEvent> hitboxes = state.clip.hitboxes();
        int bestIdx = -1;
        double bestStart = Double.POSITIVE_INFINITY;
        for (int i = 0; i < hitboxes.size(); i++) {
            if (state.triggeredHitboxes.contains(i)) {
                continue;
            }
            HitboxEvent hb = hitboxes.get(i);
            if (hb.hitstopFrames() <= 0) {
                continue;
            }
            double sf = hb.startFrame();
            if (sf >= prevFrame - 1e-9 && sf <= nextFrame + 1e-9 && sf < bestStart) {
                bestStart = sf;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static double activeTimeScale(MotionTimeline clip, double frame) {
        double scale = 1.0;
        for (CutinEvent cutin : clip.cutin()) {
            if (frame >= cutin.startFrame() && frame <= cutin.endFrame() && cutin.timeScale() > 0f) {
                scale = Math.min(scale, cutin.timeScale());
            }
        }
        return Math.max(0.05, scale);
    }

    public static float computeBlendWeight(int totalFrames, double currentFrame) {
        if (totalFrames <= 0 || !Double.isFinite(currentFrame)) {
            return 0.0f;
        }
        if (currentFrame >= totalFrames) {
            return 0.0f;
        }
        double fadeSpan = Math.min(BLEND_OUT_FRAMES, totalFrames);
        double fadeStart = totalFrames - fadeSpan;
        if (currentFrame <= fadeStart) {
            return 1.0f;
        }
        double ratio = Math.max(0.0, Math.min(1.0, (totalFrames - currentFrame) / fadeSpan));
        double smooth = ratio * ratio * (3.0 - 2.0 * ratio);
        return (float) smooth;
    }

    private static List<Vec3f> sanitizeTargetPoints(List<Vec3f> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<Vec3f> clean = new ArrayList<>(Math.min(raw.size(), CombatActorMotionCodec.MAX_TARGETS));
        for (Vec3f pt : raw) {
            if (pt == null) {
                continue;
            }
            clean.add(pt);
            if (clean.size() >= CombatActorMotionCodec.MAX_TARGETS) {
                break;
            }
        }
        return clean.isEmpty() ? List.of() : Collections.unmodifiableList(clean);
    }

    private static EvaluatedFrame evaluateStateFrame(ActorState state) {
        EvaluatedFrame target = MotionTimelineEvaluator.evaluate(state.clip, state.currentFrame);
        if (state.fromPose == null || state.blendInFrames <= 0.0) {
            return target;
        }
        double elapsed = Math.max(0.0, state.currentFrame - state.startFrame);
        if (elapsed >= state.blendInFrames) {
            return target;
        }
        double u = Math.max(0.0, Math.min(1.0, elapsed / state.blendInFrames));
        double inv = 1.0 - u;
        double easeOutCubic = 1.0 - inv * inv * inv;
        return MotionPoseBlender.blendFrames(state.fromPose, target, (float) easeOutCubic);
    }

    private static float computeHitstopJitterX(
            long nowNanos, double remainingHitstopSeconds, double initialHitstopSeconds) {
        double t = nowNanos / 1_000_000_000.0;
        double wave = Math.sin(t * 157.0 + remainingHitstopSeconds * 73.0 + 0.85);
        if (Math.abs(wave) < 0.05) {
            wave = wave >= 0.0 ? 0.25 : -0.25;
        }
        double progress =
                initialHitstopSeconds > 1e-9
                        ? Math.max(
                                0.0,
                                Math.min(
                                        1.0,
                                        1.0 - (remainingHitstopSeconds / initialHitstopSeconds)))
                        : 0.0;
        double decay = Math.exp(-progress * 3.0);
        return (float) (wave * HITSTOP_JITTER_AMPLITUDE * decay);
    }
}
