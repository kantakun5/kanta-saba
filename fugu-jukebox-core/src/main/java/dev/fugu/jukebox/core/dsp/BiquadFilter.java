package dev.fugu.jukebox.core.dsp;

import dev.fugu.jukebox.core.model.EqBand;

import java.util.Objects;

/**
 * Double-precision RBJ Audio EQ Cookbook biquad filter (LOW_SHELF, PEAKING, HIGH_SHELF)
 * with a0 normalization, Transposed Direct Form II state, denormal flush, and stability guards (JB-09).
 */
public final class BiquadFilter {
    private static final double DENORMAL_THRESHOLD = 1e-24;

    public record Coefficients(double b0, double b1, double b2, double a1, double a2) {
        public static final Coefficients IDENTITY = new Coefficients(1.0, 0.0, 0.0, 0.0, 0.0);

        public boolean isIdentity() {
            return b0 == 1.0 && b1 == 0.0 && b2 == 0.0 && a1 == 0.0 && a2 == 0.0;
        }

        /**
         * Exact analytical magnitude |H(e^{jw})| at the given frequency and sample rate.
         */
        public double magnitudeAt(double freqHz, double sampleRate) {
            if (isIdentity() || !Double.isFinite(freqHz) || !Double.isFinite(sampleRate) || sampleRate <= 0.0) {
                return 1.0;
            }
            double w = 2.0 * Math.PI * freqHz / sampleRate;
            double cosW = Math.cos(w);
            double sinW = Math.sin(w);
            double cos2W = Math.cos(2.0 * w);
            double sin2W = Math.sin(2.0 * w);

            double numRe = b0 + b1 * cosW + b2 * cos2W;
            double numIm = -b1 * sinW - b2 * sin2W;
            double denRe = 1.0 + a1 * cosW + a2 * cos2W;
            double denIm = -a1 * sinW - a2 * sin2W;
            double denMagSq = denRe * denRe + denIm * denIm;
            if (denMagSq <= 1e-30 || !Double.isFinite(denMagSq)) {
                return 1.0;
            }
            double mag = Math.sqrt((numRe * numRe + numIm * numIm) / denMagSq);
            return Double.isFinite(mag) ? mag : 1.0;
        }
    }

    private Coefficients coeff;
    private double z1;
    private double z2;

    public BiquadFilter() {
        this(Coefficients.IDENTITY);
    }

    public BiquadFilter(Coefficients coefficients) {
        this.coeff = Objects.requireNonNull(coefficients, "coefficients");
    }

    public void setCoefficients(Coefficients coefficients) {
        this.coeff = Objects.requireNonNull(coefficients, "coefficients");
    }

    public Coefficients getCoefficients() {
        return coeff;
    }

    public void reset() {
        this.z1 = 0.0;
        this.z2 = 0.0;
    }

    public double process(double x) {
        if (!Double.isFinite(x)) {
            x = 0.0;
        }
        Coefficients c = this.coeff;
        if (c.isIdentity()) {
            return x;
        }
        double y = c.b0() * x + z1;
        double nz1 = c.b1() * x - c.a1() * y + z2;
        double nz2 = c.b2() * x - c.a2() * y;
        z1 = flushDenormal(nz1);
        z2 = flushDenormal(nz2);
        if (!Double.isFinite(y)) {
            reset();
            return 0.0;
        }
        return y;
    }

    public static Coefficients design(EqBand band, double sampleRate) {
        Objects.requireNonNull(band, "band");
        if (!Double.isFinite(sampleRate) || sampleRate <= 0.0) {
            throw new IllegalArgumentException("sampleRate must be positive finite: " + sampleRate);
        }
        if (Math.abs(band.gainDb()) < 1e-6) {
            return Coefficients.IDENTITY;
        }
        double maxFreq = sampleRate * 0.48;
        double freq = Math.max(EqBand.MIN_FREQ_HZ, Math.min(maxFreq, band.freqHz()));
        double q = Math.max(EqBand.MIN_Q, Math.min(EqBand.MAX_Q, band.q()));
        double gainDb = Math.max(EqBand.MIN_GAIN_DB, Math.min(EqBand.MAX_GAIN_DB, band.gainDb()));

        double a = Math.pow(10.0, gainDb / 40.0);
        double w0 = 2.0 * Math.PI * freq / sampleRate;
        double cosW0 = Math.cos(w0);
        double sinW0 = Math.sin(w0);
        double alpha = sinW0 / (2.0 * q);
        double twoSqrtAAlpha = 2.0 * Math.sqrt(a) * alpha;

        double b0, b1, b2, a0, a1, a2;
        switch (band.type()) {
            case PEAKING -> {
                b0 = 1.0 + alpha * a;
                b1 = -2.0 * cosW0;
                b2 = 1.0 - alpha * a;
                a0 = 1.0 + alpha / a;
                a1 = -2.0 * cosW0;
                a2 = 1.0 - alpha / a;
            }
            case LOW_SHELF -> {
                b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha);
                b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0);
                b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha);
                a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha;
                a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0);
                a2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha;
            }
            case HIGH_SHELF -> {
                b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha);
                b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0);
                b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha);
                a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha;
                a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0);
                a2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha;
            }
            default -> {
                return Coefficients.IDENTITY;
            }
        }

        if (!Double.isFinite(a0) || Math.abs(a0) < 1e-18) {
            return Coefficients.IDENTITY;
        }
        double nb0 = b0 / a0;
        double nb1 = b1 / a0;
        double nb2 = b2 / a0;
        double na1 = a1 / a0;
        double na2 = a2 / a0;

        if (!Double.isFinite(nb0) || !Double.isFinite(nb1) || !Double.isFinite(nb2)
                || !Double.isFinite(na1) || !Double.isFinite(na2)) {
            return Coefficients.IDENTITY;
        }
        // Verify Jury / pole stability for 1 + a1*z^-1 + a2*z^-2
        if (Math.abs(na2) >= 1.0 || Math.abs(na1) >= 1.0 + na2) {
            return Coefficients.IDENTITY;
        }
        return new Coefficients(nb0, nb1, nb2, na1, na2);
    }

    private static double flushDenormal(double v) {
        return (!Double.isFinite(v) || Math.abs(v) < DENORMAL_THRESHOLD) ? 0.0 : v;
    }
}
