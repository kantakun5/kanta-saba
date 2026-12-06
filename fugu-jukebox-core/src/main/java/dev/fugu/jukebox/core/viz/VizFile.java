package dev.fugu.jukebox.core.viz;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Objects;
import java.util.zip.CRC32;

/**
 * Compact binary visualizer + beat analysis file (.viz) with trailing CRC32 integrity check.
 *
 * Layout (big-endian):
 *   [0..3]   Magic "FGVZ"
 *   [4..7]   int version (1)
 *   [8..11]  float bpm
 *   [12..15] int frameStepMs (default 50)
 *   [16..19] int bandCount (16)
 *   [20..23] int frameCount (0..72000)
 *   [24..27] int beatCount (0..72000)
 *   [...]    int[beatCount] beatMs
 *   [...]    byte[frameCount * bandCount] unsigned 0..255 band energies
 *   [last 4] int crc32 over all preceding bytes
 */
public final class VizFile {
    public static final byte[] MAGIC = {'F', 'G', 'V', 'Z'};
    public static final int VERSION = 1;
    public static final int DEFAULT_FRAME_STEP_MS = 50;
    public static final int BAND_COUNT = 16;
    public static final int MAX_FRAMES = 72_000; // 1 hour at 50ms/frame
    public static final int MAX_BEATS = 72_000;
    private static final int HEADER_BYTES = 28;
    private static final int CRC_BYTES = 4;
    private static final int MAX_FILE_BYTES = HEADER_BYTES + MAX_BEATS * 4 + MAX_FRAMES * BAND_COUNT + CRC_BYTES;

    private final float bpm;
    private final int frameStepMs;
    private final int bandCount;
    private final int frameCount;
    private final int[] beatMs;
    private final byte[] bandEnergies;

    public VizFile(
            float bpm,
            int frameStepMs,
            int bandCount,
            int frameCount,
            int[] beatMs,
            byte[] bandEnergies
    ) {
        if (!Float.isFinite(bpm) || bpm < 0.0f || bpm > 400.0f) {
            throw new IllegalArgumentException("Invalid bpm: " + bpm);
        }
        if (frameStepMs <= 0 || frameStepMs > 1000) {
            throw new IllegalArgumentException("Invalid frameStepMs: " + frameStepMs);
        }
        if (bandCount != BAND_COUNT) {
            throw new IllegalArgumentException("Expected bandCount " + BAND_COUNT + ", got " + bandCount);
        }
        if (frameCount < 0 || frameCount > MAX_FRAMES) {
            throw new IllegalArgumentException("frameCount out of bounds [0, " + MAX_FRAMES + "]: " + frameCount);
        }
        Objects.requireNonNull(beatMs, "beatMs");
        if (beatMs.length > MAX_BEATS) {
            throw new IllegalArgumentException("beatCount exceeds max " + MAX_BEATS + ": " + beatMs.length);
        }
        for (int b : beatMs) {
            if (b < 0) {
                throw new IllegalArgumentException("Negative beat timestamp: " + b);
            }
        }
        Objects.requireNonNull(bandEnergies, "bandEnergies");
        long expectedBytes = (long) frameCount * bandCount;
        if (bandEnergies.length != expectedBytes) {
            throw new IllegalArgumentException(
                    "bandEnergies length mismatch: expected " + expectedBytes + ", got " + bandEnergies.length
            );
        }
        this.bpm = bpm;
        this.frameStepMs = frameStepMs;
        this.bandCount = bandCount;
        this.frameCount = frameCount;
        this.beatMs = beatMs.clone();
        this.bandEnergies = bandEnergies.clone();
    }

    public float bpm() {
        return bpm;
    }

    public int frameStepMs() {
        return frameStepMs;
    }

    public int bandCount() {
        return bandCount;
    }

    public int frameCount() {
        return frameCount;
    }

    public int beatCount() {
        return beatMs.length;
    }

    public int[] beatMs() {
        return beatMs.clone();
    }

    public byte[] bandEnergies() {
        return bandEnergies.clone();
    }

    public byte[] frameBytes(int frameIndex) {
        if (frameIndex < 0 || frameIndex >= frameCount) {
            throw new IndexOutOfBoundsException("frameIndex out of range: " + frameIndex);
        }
        int offset = frameIndex * bandCount;
        return Arrays.copyOfRange(bandEnergies, offset, offset + bandCount);
    }

    public int bandEnergyUnsigned(int frameIndex, int bandIndex) {
        if (frameIndex < 0 || frameIndex >= frameCount) {
            throw new IndexOutOfBoundsException("frameIndex out of range: " + frameIndex);
        }
        if (bandIndex < 0 || bandIndex >= bandCount) {
            throw new IndexOutOfBoundsException("bandIndex out of range: " + bandIndex);
        }
        return bandEnergies[frameIndex * bandCount + bandIndex] & 0xFF;
    }

    public boolean isBeatNear(int timeMs, int windowMs) {
        int w = Math.max(0, windowMs);
        for (int b : beatMs) {
            if (Math.abs(b - timeMs) <= w) {
                return true;
            }
        }
        return false;
    }

    public byte[] toBytes() {
        int bodyLen = HEADER_BYTES + beatMs.length * 4 + bandEnergies.length;
        ByteBuffer buf = ByteBuffer.allocate(bodyLen + CRC_BYTES).order(ByteOrder.BIG_ENDIAN);
        buf.put(MAGIC);
        buf.putInt(VERSION);
        buf.putFloat(bpm);
        buf.putInt(frameStepMs);
        buf.putInt(bandCount);
        buf.putInt(frameCount);
        buf.putInt(beatMs.length);
        for (int b : beatMs) {
            buf.putInt(b);
        }
        buf.put(bandEnergies);
        byte[] raw = buf.array();
        CRC32 crc = new CRC32();
        crc.update(raw, 0, bodyLen);
        buf.putInt((int) crc.getValue());
        return raw;
    }

    public static VizFile fromBytes(byte[] data) {
        if (data == null || data.length < HEADER_BYTES + CRC_BYTES) {
            throw new IllegalArgumentException("VizFile too short");
        }
        if (data.length > MAX_FILE_BYTES) {
            throw new IllegalArgumentException("VizFile exceeds maximum allowed size");
        }
        if (data[0] != MAGIC[0] || data[1] != MAGIC[1] || data[2] != MAGIC[2] || data[3] != MAGIC[3]) {
            throw new IllegalArgumentException("Invalid VizFile magic");
        }
        int bodyLen = data.length - CRC_BYTES;
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
        int storedCrc = buf.getInt(bodyLen);
        CRC32 crc = new CRC32();
        crc.update(data, 0, bodyLen);
        int computedCrc = (int) crc.getValue();
        if (storedCrc != computedCrc) {
            throw new IllegalArgumentException("VizFile CRC32 checksum mismatch");
        }

        buf.position(4);
        int version = buf.getInt();
        if (version != VERSION) {
            throw new IllegalArgumentException("Unsupported VizFile version: " + version);
        }
        float bpm = buf.getFloat();
        int frameStepMs = buf.getInt();
        int bandCount = buf.getInt();
        int frameCount = buf.getInt();
        int beatCount = buf.getInt();

        if (!Float.isFinite(bpm) || bpm < 0.0f || bpm > 400.0f) {
            throw new IllegalArgumentException("Invalid VizFile bpm: " + bpm);
        }
        if (frameStepMs <= 0 || frameStepMs > 1000) {
            throw new IllegalArgumentException("Invalid VizFile frameStepMs: " + frameStepMs);
        }
        if (bandCount != BAND_COUNT) {
            throw new IllegalArgumentException("Invalid VizFile bandCount: " + bandCount);
        }
        if (frameCount < 0 || frameCount > MAX_FRAMES) {
            throw new IllegalArgumentException("VizFile frameCount out of bounds: " + frameCount);
        }
        if (beatCount < 0 || beatCount > MAX_BEATS) {
            throw new IllegalArgumentException("VizFile beatCount out of bounds: " + beatCount);
        }

        long expectedTotal = (long) HEADER_BYTES + (long) beatCount * 4L + (long) frameCount * (long) bandCount + CRC_BYTES;
        if (expectedTotal != data.length) {
            throw new IllegalArgumentException(
                    "VizFile length mismatch: expected " + expectedTotal + ", got " + data.length
            );
        }

        int[] beats = new int[beatCount];
        for (int i = 0; i < beatCount; i++) {
            int ts = buf.getInt();
            if (ts < 0) {
                throw new IllegalArgumentException("Negative beat timestamp at index " + i);
            }
            beats[i] = ts;
        }
        byte[] energies = new byte[frameCount * bandCount];
        buf.get(energies);
        return new VizFile(bpm, frameStepMs, bandCount, frameCount, beats, energies);
    }

    public static VizFile readFrom(InputStream in) throws IOException {
        Objects.requireNonNull(in, "in");
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        byte[] buf = new byte[8192];
        int total = 0;
        int read;
        while ((read = in.read(buf)) != -1) {
            total += read;
            if (total > MAX_FILE_BYTES) {
                throw new IOException("VizFile stream exceeds maximum allowed size");
            }
            out.write(buf, 0, read);
        }
        try {
            return fromBytes(out.toByteArray());
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid VizFile data: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof VizFile that)) return false;
        return Float.compare(that.bpm, bpm) == 0
                && frameStepMs == that.frameStepMs
                && bandCount == that.bandCount
                && frameCount == that.frameCount
                && Arrays.equals(beatMs, that.beatMs)
                && Arrays.equals(bandEnergies, that.bandEnergies);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(bpm, frameStepMs, bandCount, frameCount);
        result = 31 * result + Arrays.hashCode(beatMs);
        result = 31 * result + Arrays.hashCode(bandEnergies);
        return result;
    }
}
