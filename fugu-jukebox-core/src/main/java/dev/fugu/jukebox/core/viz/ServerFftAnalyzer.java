package dev.fugu.jukebox.core.viz;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Streaming pure-Java radix-2 Cooley-Tukey 1024-point Hann-windowed FFT analyzer
 * and spectral-flux onset / BPM detector.
 * Processes 22050Hz mono 16-bit LE PCM incrementally without loading the full song into heap.
 */
public final class ServerFftAnalyzer {
    public static final int FFT_SIZE = 1024;
    public static final int DEFAULT_SAMPLE_RATE_HZ = 22050;
    public static final int FRAME_STEP_MS = VizFile.DEFAULT_FRAME_STEP_MS; // 50ms
    public static final int HOP_SAMPLES_22050 = 1102; // 22050 * 0.05
    public static final int BAND_COUNT = VizFile.BAND_COUNT; // 16
    public static final double MIN_FREQ_HZ = 30.0;
    public static final double MAX_FREQ_HZ = 10500.0;
    public static final float MIN_BPM = 60.0f;
    public static final float MAX_BPM = 190.0f;

    private static final double DB_FLOOR = -60.0;
    private static final int MIN_BEAT_INTERVAL_MS = 250;
    private static final int MEDIAN_HALF_WINDOW = 7;

    private static final double[] HANN_WINDOW = new double[FFT_SIZE];
    private static final int[] BIT_REVERSAL = new int[FFT_SIZE];
    private static final double[] BAND_EDGES_HZ = new double[BAND_COUNT + 1];
    private static final double[] BAND_CENTERS_HZ = new double[BAND_COUNT];

    static {
        for (int i = 0; i < FFT_SIZE; i++) {
            HANN_WINDOW[i] = 0.5 * (1.0 - Math.cos((2.0 * Math.PI * i) / (FFT_SIZE - 1)));
        }
        int bits = Integer.numberOfTrailingZeros(FFT_SIZE);
        for (int i = 0; i < FFT_SIZE; i++) {
            BIT_REVERSAL[i] = Integer.reverse(i) >>> (32 - bits);
        }
        double ratio = MAX_FREQ_HZ / MIN_FREQ_HZ;
        for (int i = 0; i <= BAND_COUNT; i++) {
            BAND_EDGES_HZ[i] = MIN_FREQ_HZ * Math.pow(ratio, (double) i / BAND_COUNT);
        }
        for (int i = 0; i < BAND_COUNT; i++) {
            BAND_CENTERS_HZ[i] = Math.sqrt(BAND_EDGES_HZ[i] * BAND_EDGES_HZ[i + 1]);
        }
    }

    private ServerFftAnalyzer() {
    }

    public static double[] bandCenterFrequenciesHz() {
        return BAND_CENTERS_HZ.clone();
    }

    public static double[] bandEdgeFrequenciesHz() {
        return BAND_EDGES_HZ.clone();
    }

    /**
     * Returns the 0..15 log-spaced band index containing the given frequency in Hz.
     */
    public static int bandIndexForFrequency(double freqHz) {
        if (freqHz <= BAND_EDGES_HZ[0]) {
            return 0;
        }
        if (freqHz >= BAND_EDGES_HZ[BAND_COUNT]) {
            return BAND_COUNT - 1;
        }
        for (int i = 0; i < BAND_COUNT; i++) {
            if (freqHz >= BAND_EDGES_HZ[i] && freqHz < BAND_EDGES_HZ[i + 1]) {
                return i;
            }
        }
        return BAND_COUNT - 1;
    }

    /**
     * Streams 22050Hz mono 16-bit signed little-endian PCM from {@code pcmStream} and produces a {@link VizFile}.
     */
    public static VizFile analyzePcm22050Mono16LE(InputStream pcmStream) throws IOException {
        return analyzePcmMono16LE(pcmStream, DEFAULT_SAMPLE_RATE_HZ, HOP_SAMPLES_22050, FRAME_STEP_MS);
    }

    public static VizFile analyzePcmMono16LE(
            InputStream pcmStream,
            int sampleRateHz,
            int hopSamples,
            int frameStepMs
    ) throws IOException {
        Objects.requireNonNull(pcmStream, "pcmStream");
        if (sampleRateHz <= 0 || hopSamples <= 0 || frameStepMs <= 0) {
            throw new IllegalArgumentException("Invalid analyzer parameters");
        }

        int[][] bandBinRanges = computeBandBinRanges(sampleRateHz);
        short[] window = new short[FFT_SIZE];
        byte[] ioBuf = new byte[Math.max(FFT_SIZE, hopSamples) * 2];
        double[] re = new double[FFT_SIZE];
        double[] im = new double[FFT_SIZE];
        int halfSpectrum = FFT_SIZE / 2;
        double[] curMag = new double[halfSpectrum];
        double[] prevMag = new double[halfSpectrum];

        ByteArrayOutputStream energiesOut = new ByteArrayOutputStream(16_384);
        double[] fluxSeries = new double[256];
        int frameCount = 0;

        // Read first FFT_SIZE samples
        int firstRead = readSamples16LE(pcmStream, window, 0, FFT_SIZE, ioBuf);
        if (firstRead == 0) {
            return new VizFile(0.0f, frameStepMs, BAND_COUNT, 0, new int[0], new byte[0]);
        }
        if (firstRead < FFT_SIZE) {
            Arrays.fill(window, firstRead, FFT_SIZE, (short) 0);
        }

        while (frameCount < VizFile.MAX_FRAMES) {
            // Windowed FFT
            for (int i = 0; i < FFT_SIZE; i++) {
                re[i] = (window[i] / 32768.0) * HANN_WINDOW[i];
                im[i] = 0.0;
            }
            fft(re, im);

            double scale = 4.0 / FFT_SIZE; // single-sided Hann coherent gain normalization
            for (int k = 0; k < halfSpectrum; k++) {
                curMag[k] = Math.hypot(re[k], im[k]) * scale;
            }

            // 16 log-spaced band energies
            for (int b = 0; b < BAND_COUNT; b++) {
                int lo = bandBinRanges[b][0];
                int hi = bandBinRanges[b][1];
                double sumSq = 0.0;
                int count = 0;
                for (int k = lo; k <= hi; k++) {
                    double m = curMag[k];
                    sumSq += m * m;
                    count++;
                }
                double rms = count > 0 ? Math.sqrt(sumSq / count) : 0.0;
                double db = 20.0 * Math.log10(Math.max(rms, 1e-6));
                double norm = (db - DB_FLOOR) / (-DB_FLOOR);
                if (norm < 0.0) norm = 0.0;
                if (norm > 1.0) norm = 1.0;
                energiesOut.write((int) Math.round(norm * 255.0));
            }

            // Half-wave rectified spectral flux (frame 0 initializes prevMag without spurious onset)
            double flux = 0.0;
            if (frameCount > 0) {
                for (int k = 1; k < halfSpectrum; k++) {
                    double diff = curMag[k] - prevMag[k];
                    if (diff > 0.0) {
                        flux += diff;
                    }
                }
            }
            if (frameCount == fluxSeries.length) {
                fluxSeries = Arrays.copyOf(fluxSeries, fluxSeries.length * 2);
            }
            fluxSeries[frameCount] = flux;
            System.arraycopy(curMag, 0, prevMag, 0, halfSpectrum);
            frameCount++;

            if (firstRead < FFT_SIZE) {
                break;
            }

            // Advance stream by hopSamples
            if (hopSamples >= FFT_SIZE) {
                int skipSamples = hopSamples - FFT_SIZE;
                if (skipSamples > 0 && !skipSamples16LE(pcmStream, skipSamples, ioBuf)) {
                    break;
                }
                int got = readSamples16LE(pcmStream, window, 0, FFT_SIZE, ioBuf);
                if (got == 0) {
                    break;
                }
                if (got < FFT_SIZE) {
                    Arrays.fill(window, got, FFT_SIZE, (short) 0);
                    firstRead = got; // process final zero-padded tail frame then stop
                }
            } else {
                int keep = FFT_SIZE - hopSamples;
                System.arraycopy(window, hopSamples, window, 0, keep);
                int got = readSamples16LE(pcmStream, window, keep, hopSamples, ioBuf);
                if (got == 0) {
                    break;
                }
                if (got < hopSamples) {
                    Arrays.fill(window, keep + got, FFT_SIZE, (short) 0);
                    firstRead = got; // final tail frame
                }
            }
        }

        int[] beats = detectBeats(fluxSeries, frameCount, frameStepMs);
        float bpm = estimateBpm(beats);
        return new VizFile(bpm, frameStepMs, BAND_COUNT, frameCount, beats, energiesOut.toByteArray());
    }

    /**
     * In-place radix-2 Cooley-Tukey FFT on arrays of length {@link #FFT_SIZE}.
     */
    static void fft(double[] re, double[] im) {
        int n = FFT_SIZE;
        for (int i = 0; i < n; i++) {
            int rev = BIT_REVERSAL[i];
            if (i < rev) {
                double tr = re[i];
                re[i] = re[rev];
                re[rev] = tr;
                double ti = im[i];
                im[i] = im[rev];
                im[rev] = ti;
            }
        }
        for (int size = 2; size <= n; size <<= 1) {
            int half = size >>> 1;
            double angleStep = -2.0 * Math.PI / size;
            double wStepRe = Math.cos(angleStep);
            double wStepIm = Math.sin(angleStep);
            for (int i = 0; i < n; i += size) {
                double wr = 1.0;
                double wi = 0.0;
                for (int j = 0; j < half; j++) {
                    int u = i + j;
                    int v = u + half;
                    double tr = wr * re[v] - wi * im[v];
                    double ti = wr * im[v] + wi * re[v];
                    re[v] = re[u] - tr;
                    im[v] = im[u] - ti;
                    re[u] += tr;
                    im[u] += ti;
                    double nextWr = wr * wStepRe - wi * wStepIm;
                    wi = wr * wStepIm + wi * wStepRe;
                    wr = nextWr;
                }
            }
        }
    }

    private static int[][] computeBandBinRanges(int sampleRateHz) {
        double binWidth = (double) sampleRateHz / FFT_SIZE;
        int maxBin = (FFT_SIZE / 2) - 1;
        int[][] ranges = new int[BAND_COUNT][2];
        for (int b = 0; b < BAND_COUNT; b++) {
            int lo = (int) Math.ceil(BAND_EDGES_HZ[b] / binWidth);
            int hi = (int) Math.floor(BAND_EDGES_HZ[b + 1] / binWidth);
            if (lo > hi) {
                int nearest = (int) Math.round(BAND_CENTERS_HZ[b] / binWidth);
                lo = nearest;
                hi = nearest;
            }
            lo = Math.max(1, Math.min(maxBin, lo));
            hi = Math.max(lo, Math.min(maxBin, hi));
            ranges[b][0] = lo;
            ranges[b][1] = hi;
        }
        return ranges;
    }

    private static int[] detectBeats(double[] flux, int frameCount, int frameStepMs) {
        if (frameCount < 3) {
            return new int[0];
        }
        double sumFlux = 0.0;
        for (int i = 1; i < frameCount; i++) {
            sumFlux += flux[i];
        }
        double globalMean = sumFlux / Math.max(1, frameCount - 1);
        double floor = Math.max(0.08, globalMean * 0.5);

        double[] scratch = new double[MEDIAN_HALF_WINDOW * 2 + 1];
        List<Integer> beats = new ArrayList<>();
        int lastBeatMs = -MIN_BEAT_INTERVAL_MS;

        for (int t = 1; t < frameCount; t++) {
            double current = flux[t];
            double prev = flux[t - 1];
            double next = (t + 1 < frameCount) ? flux[t + 1] : 0.0;
            if (current < prev || current <= next) {
                continue;
            }
            int winStart = Math.max(1, t - MEDIAN_HALF_WINDOW);
            int winEnd = Math.min(frameCount - 1, t + MEDIAN_HALF_WINDOW);
            int len = 0;
            for (int i = winStart; i <= winEnd; i++) {
                scratch[len++] = flux[i];
            }
            Arrays.sort(scratch, 0, len);
            double median = scratch[len / 2];
            double threshold = median * 1.5 + floor;
            int timeMs = t * frameStepMs;
            if (current > threshold && (timeMs - lastBeatMs) >= MIN_BEAT_INTERVAL_MS) {
                beats.add(timeMs);
                lastBeatMs = timeMs;
            }
        }

        int[] result = new int[beats.size()];
        for (int i = 0; i < beats.size(); i++) {
            result[i] = beats.get(i);
        }
        return result;
    }

    private static float estimateBpm(int[] beats) {
        if (beats.length < 2) {
            return 0.0f;
        }
        double[] bpms = new double[beats.length - 1];
        int count = 0;
        for (int i = 1; i < beats.length; i++) {
            int dt = beats[i] - beats[i - 1];
            if (dt < 200 || dt > 2500) {
                continue;
            }
            double bpm = 60_000.0 / dt;
            while (bpm < MIN_BPM) {
                bpm *= 2.0;
            }
            while (bpm > MAX_BPM) {
                bpm /= 2.0;
            }
            bpms[count++] = bpm;
        }
        if (count == 0) {
            return 0.0f;
        }
        Arrays.sort(bpms, 0, count);
        double median = bpms[count / 2];
        return (float) Math.max(MIN_BPM, Math.min(MAX_BPM, median));
    }

    private static int readSamples16LE(InputStream in, short[] dst, int dstOffset, int sampleCount, byte[] ioBuf)
            throws IOException {
        int bytesNeeded = sampleCount * 2;
        int bytesRead = 0;
        while (bytesRead < bytesNeeded) {
            int n = in.read(ioBuf, bytesRead, bytesNeeded - bytesRead);
            if (n == -1) {
                break;
            }
            bytesRead += n;
        }
        int samplesRead = bytesRead / 2;
        for (int i = 0; i < samplesRead; i++) {
            int lo = ioBuf[2 * i] & 0xFF;
            int hi = ioBuf[2 * i + 1];
            dst[dstOffset + i] = (short) ((hi << 8) | lo);
        }
        return samplesRead;
    }

    private static boolean skipSamples16LE(InputStream in, int sampleCount, byte[] ioBuf) throws IOException {
        int bytesRemaining = sampleCount * 2;
        while (bytesRemaining > 0) {
            int chunk = Math.min(bytesRemaining, ioBuf.length);
            int n = in.read(ioBuf, 0, chunk);
            if (n == -1) {
                return false;
            }
            bytesRemaining -= n;
        }
        return true;
    }
}
