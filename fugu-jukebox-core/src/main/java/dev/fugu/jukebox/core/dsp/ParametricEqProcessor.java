package dev.fugu.jukebox.core.dsp;

import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.EqBand;
import dev.fugu.jukebox.core.model.EqProfile;
import dev.fugu.jukebox.core.policy.EffectiveEq;
import dev.fugu.jukebox.core.viz.ServerFftAnalyzer;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 48kHz stereo 10-band parametric EQ processor supporting 1 or 2 cascaded {@link EqProfile} stages,
 * 64-sample block-boundary smooth crossfading on profile switch, stereo-linked soft limiting
 * (threshold -1 dBFS = 0.891) preserving stereo balance, and finite/range clamping (JB-09, JB-38).
 */
public final class ParametricEqProcessor {
    public static final double DEFAULT_SAMPLE_RATE = 48_000.0;
    public static final int BLOCK_SIZE = 64;
    public static final double LIMITER_THRESHOLD = 0.8912509381337456; // -1 dBFS (~0.891)
    private static final double LIMITER_HEADROOM = 1.0 - LIMITER_THRESHOLD;

    private final double sampleRate;
    private final AtomicReference<EffectiveEq> pendingEq = new AtomicReference<>();
    private EffectiveEq activeEq;
    private StageChain activeChain;
    private StageChain previousChain;
    private int crossfadeRemaining;
    private int blockSampleCounter;
    private boolean hasProcessedSamples;

    public ParametricEqProcessor() {
        this(DEFAULT_SAMPLE_RATE);
    }

    public ParametricEqProcessor(double sampleRate) {
        if (!Double.isFinite(sampleRate) || sampleRate <= 0.0) {
            throw new IllegalArgumentException("sampleRate must be positive finite: " + sampleRate);
        }
        this.sampleRate = sampleRate;
        this.activeEq = new EffectiveEq(DefaultEqProfiles.FLAT, null);
        this.activeChain = buildChain(this.activeEq, sampleRate);
        this.previousChain = null;
        this.crossfadeRemaining = 0;
        this.blockSampleCounter = 0;
        this.hasProcessedSamples = false;
    }

    public double sampleRate() {
        return sampleRate;
    }

    public void setProfile(EqProfile listenerProfile) {
        Objects.requireNonNull(listenerProfile, "listenerProfile");
        setEffectiveEq(new EffectiveEq(listenerProfile, null));
    }

    public void setStages(EqProfile listenerStage, EqProfile emitterStageOrNull) {
        setEffectiveEq(new EffectiveEq(listenerStage, emitterStageOrNull));
    }

    public void setEffectiveEq(EffectiveEq effectiveEq) {
        Objects.requireNonNull(effectiveEq, "effectiveEq");
        this.pendingEq.set(effectiveEq);
    }

    EffectiveEq activeEqForTest() {
        return activeEq;
    }

    EffectiveEq pendingEqForTest() {
        return pendingEq.get();
    }

    int crossfadeRemainingForTest() {
        return crossfadeRemaining;
    }

    public void reset() {
        EffectiveEq pending = this.pendingEq.getAndSet(null);
        if (pending != null) {
            this.activeEq = pending;
            this.activeChain = buildChain(pending, sampleRate);
        } else {
            this.activeChain.reset();
        }
        this.previousChain = null;
        this.crossfadeRemaining = 0;
        this.blockSampleCounter = 0;
        this.hasProcessedSamples = false;
    }

    public void processInterleaved(float[] interleavedStereo) {
        Objects.requireNonNull(interleavedStereo, "interleavedStereo");
        processInterleaved(interleavedStereo, 0, interleavedStereo.length / 2);
    }

    public void processInterleaved(float[] interleavedStereo, int floatOffset, int stereoFrameCount) {
        Objects.requireNonNull(interleavedStereo, "interleavedStereo");
        if (floatOffset < 0 || stereoFrameCount < 0 || floatOffset + stereoFrameCount * 2 > interleavedStereo.length) {
            throw new IllegalArgumentException("Invalid stereo buffer range");
        }
        for (int f = 0; f < stereoFrameCount; f++) {
            if (blockSampleCounter == 0) {
                applyPendingAtBlockBoundary();
            }

            int idx = floatOffset + f * 2;
            double inL = sanitizeInput(interleavedStereo[idx]);
            double inR = sanitizeInput(interleavedStereo[idx + 1]);

            double outL;
            double outR;
            if (previousChain != null && crossfadeRemaining > 0) {
                double oldL = previousChain.processLeft(inL);
                double oldR = previousChain.processRight(inR);
                double newL = activeChain.processLeft(inL);
                double newR = activeChain.processRight(inR);
                double t = (double) (BLOCK_SIZE - crossfadeRemaining + 1) / (double) BLOCK_SIZE;
                outL = oldL * (1.0 - t) + newL * t;
                outR = oldR * (1.0 - t) + newR * t;
                crossfadeRemaining--;
                if (crossfadeRemaining == 0) {
                    previousChain = null;
                }
            } else {
                outL = activeChain.processLeft(inL);
                outR = activeChain.processRight(inR);
            }

            // Stereo-linked soft limiter preserving exact L/R balance
            if (!Double.isFinite(outL)) outL = 0.0;
            if (!Double.isFinite(outR)) outR = 0.0;
            double peak = Math.max(Math.abs(outL), Math.abs(outR));
            if (peak > LIMITER_THRESHOLD) {
                double excess = peak - LIMITER_THRESHOLD;
                double limitedPeak = LIMITER_THRESHOLD + LIMITER_HEADROOM * Math.tanh(excess / LIMITER_HEADROOM);
                double gain = limitedPeak / peak;
                outL *= gain;
                outR *= gain;
            }

            interleavedStereo[idx] = clampFiniteFloat(outL);
            interleavedStereo[idx + 1] = clampFiniteFloat(outR);

            hasProcessedSamples = true;
            blockSampleCounter++;
            if (blockSampleCounter >= BLOCK_SIZE) {
                blockSampleCounter = 0;
            }
        }
    }

    private void applyPendingAtBlockBoundary() {
        // JB-38: Never clobber an active 64-sample crossfade; keep the latest update coalesced
        // in pendingEq until the current crossfade finishes, then crossfade cleanly from the
        // completed activeChain to the latest pending chain.
        if (this.previousChain != null || this.crossfadeRemaining > 0) {
            return;
        }
        EffectiveEq pending = this.pendingEq.getAndSet(null);
        if (pending == null) {
            return;
        }
        if (pending.equals(this.activeEq)) {
            return;
        }
        StageChain nextChain = buildChain(pending, sampleRate);
        if (hasProcessedSamples) {
            this.previousChain = this.activeChain;
            this.crossfadeRemaining = BLOCK_SIZE;
        } else {
            this.previousChain = null;
            this.crossfadeRemaining = 0;
        }
        this.activeEq = pending;
        this.activeChain = nextChain;
    }

    /**
     * Computes 16 linear gain multipliers corresponding to the 16 visualizer frequency bands
     * so the HUD visualizer reflects effective listener (+ optional emitter) EQ in real time.
     */
    public static float[] computeVisualResponse16(EffectiveEq effectiveEq) {
        return computeVisualResponse16(effectiveEq, DEFAULT_SAMPLE_RATE);
    }

    public static float[] computeVisualResponse16(EffectiveEq effectiveEq, double sampleRate) {
        Objects.requireNonNull(effectiveEq, "effectiveEq");
        double[] freqs = ServerFftAnalyzer.bandCenterFrequenciesHz();
        float[] response = new float[freqs.length];

        BiquadFilter.Coefficients[] listenerCoeffs = designProfileCoeffs(effectiveEq.listenerStage(), sampleRate);
        double listenerPreamp = dbToLinear(effectiveEq.listenerStage().preampDb());

        BiquadFilter.Coefficients[] emitterCoeffs = null;
        double emitterPreamp = 1.0;
        if (effectiveEq.emitterStageOrNull() != null) {
            emitterCoeffs = designProfileCoeffs(effectiveEq.emitterStageOrNull(), sampleRate);
            emitterPreamp = dbToLinear(effectiveEq.emitterStageOrNull().preampDb());
        }

        for (int i = 0; i < freqs.length; i++) {
            double f = freqs[i];
            double mag = listenerPreamp;
            for (BiquadFilter.Coefficients c : listenerCoeffs) {
                mag *= c.magnitudeAt(f, sampleRate);
            }
            if (emitterCoeffs != null) {
                mag *= emitterPreamp;
                for (BiquadFilter.Coefficients c : emitterCoeffs) {
                    mag *= c.magnitudeAt(f, sampleRate);
                }
            }
            if (!Double.isFinite(mag) || mag < 0.0) {
                mag = 1.0;
            } else if (mag > 16.0) {
                mag = 16.0;
            }
            response[i] = (float) mag;
        }
        return response;
    }

    public static void floatToPcm16(
            float[] interleavedFloat,
            int floatOffset,
            short[] outPcm16,
            int shortOffset,
            int sampleCount
    ) {
        for (int i = 0; i < sampleCount; i++) {
            float f = interleavedFloat[floatOffset + i];
            if (!Float.isFinite(f)) {
                outPcm16[shortOffset + i] = 0;
            } else if (f >= 1.0f) {
                outPcm16[shortOffset + i] = Short.MAX_VALUE;
            } else if (f <= -1.0f) {
                outPcm16[shortOffset + i] = Short.MIN_VALUE;
            } else {
                int scaled = Math.round(f * 32767.0f);
                outPcm16[shortOffset + i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, scaled));
            }
        }
    }

    public static void pcm16ToFloat(
            short[] pcm16,
            int shortOffset,
            float[] outFloat,
            int floatOffset,
            int sampleCount
    ) {
        for (int i = 0; i < sampleCount; i++) {
            outFloat[floatOffset + i] = pcm16[shortOffset + i] / 32768.0f;
        }
    }

    private static BiquadFilter.Coefficients[] designProfileCoeffs(EqProfile profile, double sampleRate) {
        BiquadFilter.Coefficients[] coeffs = new BiquadFilter.Coefficients[EqProfile.BAND_COUNT];
        for (int i = 0; i < EqProfile.BAND_COUNT; i++) {
            EqBand band = profile.bands().get(i);
            coeffs[i] = BiquadFilter.design(band, sampleRate);
        }
        return coeffs;
    }

    private static StageChain buildChain(EffectiveEq eq, double sampleRate) {
        ProfileStage listener = new ProfileStage(eq.listenerStage(), sampleRate);
        ProfileStage emitter = eq.emitterStageOrNull() != null
                ? new ProfileStage(eq.emitterStageOrNull(), sampleRate)
                : null;
        return new StageChain(listener, emitter);
    }

    private static double dbToLinear(double db) {
        return Math.pow(10.0, db / 20.0);
    }

    private static double sanitizeInput(float v) {
        return Float.isFinite(v) ? v : 0.0;
    }

    private static float clampFiniteFloat(double v) {
        if (!Double.isFinite(v)) {
            return 0.0f;
        }
        if (v >= 1.0) {
            return 1.0f;
        }
        if (v <= -1.0) {
            return -1.0f;
        }
        return (float) v;
    }

    private static final class ProfileStage {
        private final double preampGain;
        private final boolean passthrough;
        private final BiquadFilter[] left;
        private final BiquadFilter[] right;

        ProfileStage(EqProfile profile, double sampleRate) {
            this.preampGain = dbToLinear(profile.preampDb());
            this.passthrough = profile.isFlat();
            this.left = new BiquadFilter[EqProfile.BAND_COUNT];
            this.right = new BiquadFilter[EqProfile.BAND_COUNT];
            for (int i = 0; i < EqProfile.BAND_COUNT; i++) {
                BiquadFilter.Coefficients c = BiquadFilter.design(profile.bands().get(i), sampleRate);
                this.left[i] = new BiquadFilter(c);
                this.right[i] = new BiquadFilter(c);
            }
        }

        double processLeft(double x) {
            if (passthrough) {
                return x;
            }
            double v = x * preampGain;
            for (int i = 0; i < EqProfile.BAND_COUNT; i++) {
                v = left[i].process(v);
            }
            return v;
        }

        double processRight(double x) {
            if (passthrough) {
                return x;
            }
            double v = x * preampGain;
            for (int i = 0; i < EqProfile.BAND_COUNT; i++) {
                v = right[i].process(v);
            }
            return v;
        }

        void reset() {
            for (int i = 0; i < EqProfile.BAND_COUNT; i++) {
                left[i].reset();
                right[i].reset();
            }
        }
    }

    private static final class StageChain {
        private final ProfileStage stage1;
        private final ProfileStage stage2;

        StageChain(ProfileStage stage1, ProfileStage stage2) {
            this.stage1 = stage1;
            this.stage2 = stage2;
        }

        double processLeft(double x) {
            double v = stage1.processLeft(x);
            return stage2 != null ? stage2.processLeft(v) : v;
        }

        double processRight(double x) {
            double v = stage1.processRight(x);
            return stage2 != null ? stage2.processRight(v) : v;
        }

        void reset() {
            stage1.reset();
            if (stage2 != null) {
                stage2.reset();
            }
        }
    }
}
