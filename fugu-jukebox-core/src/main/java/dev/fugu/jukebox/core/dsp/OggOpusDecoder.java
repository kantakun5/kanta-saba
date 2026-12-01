package dev.fugu.jukebox.core.dsp;

import io.github.jaredmdobson.concentus.OpusDecoder;
import io.github.jaredmdobson.concentus.OpusException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.Objects;

/**
 * Pure-Java Ogg Opus container demuxer (RFC 3533 / RFC 7845) feeding Concentus {@link OpusDecoder}.
 * Outputs interleaved 48kHz stereo float PCM in [-1.0, 1.0], handling OpusHead pre-skip,
 * output gain, OpusTags skipping, multi-page spanning packets, mono upmixing, and clean EOF/error recovery.
 */
public final class OggOpusDecoder implements AutoCloseable {
    public static final int OUTPUT_SAMPLE_RATE = 48_000;
    public static final int OUTPUT_CHANNELS = 2;
    private static final int MAX_OPUS_FRAME_SAMPLES = 5760; // 120ms @ 48kHz
    private static final int MAX_PACKET_BYTES = 65_536;

    private final InputStream input;
    private final Deque<byte[]> pendingPackets = new ArrayDeque<>();
    private final ByteArrayOutputStream packetAssembler = new ByteArrayOutputStream(1024);
    private final short[] pcmShortScratch = new short[MAX_OPUS_FRAME_SAMPLES * OUTPUT_CHANNELS];

    private OpusDecoder opusDecoder;
    private int sourceChannels;
    private int preSkip;
    private int remainingPreSkip;
    private double outputGainDb;
    private float outputGainLinear = 1.0f;
    private boolean parsedHead;
    private boolean parsedTags;
    private boolean eof;

    public OggOpusDecoder(InputStream input) {
        this.input = Objects.requireNonNull(input, "input");
    }

    public int getSampleRate() {
        return OUTPUT_SAMPLE_RATE;
    }

    public int getSourceChannels() {
        return sourceChannels;
    }

    public int getPreSkip() {
        return preSkip;
    }

    public double getOutputGainDb() {
        return outputGainDb;
    }

    /**
     * Decodes and returns the next interleaved 48kHz stereo float[] frame, or {@code null} at EOF.
     */
    public float[] decodeNextFrame() throws IOException {
        while (true) {
            byte[] packet = nextPacket();
            if (packet == null) {
                return null;
            }
            if (!parsedHead) {
                parseOpusHead(packet);
                parsedHead = true;
                continue;
            }
            if (!parsedTags) {
                if (startsWithAscii(packet, "OpusTags")) {
                    parsedTags = true;
                    continue;
                }
                // Tolerate missing OpusTags only if not a header; standard RFC 7845 always includes OpusTags
                throw new IOException("Expected OpusTags packet after OpusHead");
            }
            if (packet.length == 0) {
                continue;
            }
            int samplesPerCh;
            try {
                samplesPerCh = opusDecoder.decode(
                        packet, 0, packet.length,
                        pcmShortScratch, 0, MAX_OPUS_FRAME_SAMPLES,
                        false
                );
            } catch (OpusException e) {
                // Recover cleanly from corrupt audio packet by skipping it
                continue;
            }
            if (samplesPerCh <= 0) {
                continue;
            }

            int startSample = 0;
            if (remainingPreSkip > 0) {
                int skip = Math.min(remainingPreSkip, samplesPerCh);
                remainingPreSkip -= skip;
                startSample = skip;
                if (startSample >= samplesPerCh) {
                    continue;
                }
            }

            int emitFrames = samplesPerCh - startSample;
            float[] stereoOut = new float[emitFrames * OUTPUT_CHANNELS];
            float scale = (1.0f / 32768.0f) * outputGainLinear;
            if (sourceChannels == 1) {
                for (int i = 0; i < emitFrames; i++) {
                    float s = clampFinite(pcmShortScratch[startSample + i] * scale);
                    stereoOut[i * 2] = s;
                    stereoOut[i * 2 + 1] = s;
                }
            } else {
                for (int i = 0; i < emitFrames; i++) {
                    int srcIdx = (startSample + i) * 2;
                    stereoOut[i * 2] = clampFinite(pcmShortScratch[srcIdx] * scale);
                    stereoOut[i * 2 + 1] = clampFinite(pcmShortScratch[srcIdx + 1] * scale);
                }
            }
            return stereoOut;
        }
    }

    public static float[] decodeAll(byte[] oggBytes) throws IOException {
        Objects.requireNonNull(oggBytes, "oggBytes");
        try (OggOpusDecoder decoder = new OggOpusDecoder(new ByteArrayInputStream(oggBytes))) {
            return decodeAll(decoder);
        }
    }

    public static float[] decodeAll(InputStream input) throws IOException {
        try (OggOpusDecoder decoder = new OggOpusDecoder(input)) {
            return decodeAll(decoder);
        }
    }

    private static float[] decodeAll(OggOpusDecoder decoder) throws IOException {
        float[] acc = new float[16_384];
        int count = 0;
        float[] frame;
        while ((frame = decoder.decodeNextFrame()) != null) {
            if (count + frame.length > acc.length) {
                acc = Arrays.copyOf(acc, Math.max(acc.length * 2, count + frame.length));
            }
            System.arraycopy(frame, 0, acc, count, frame.length);
            count += frame.length;
        }
        return Arrays.copyOf(acc, count);
    }

    @Override
    public void close() throws IOException {
        eof = true;
        pendingPackets.clear();
        input.close();
    }

    private void parseOpusHead(byte[] packet) throws IOException {
        if (packet.length < 19 || !startsWithAscii(packet, "OpusHead")) {
            throw new IOException("Invalid OpusHead header");
        }
        int version = packet[8] & 0xFF;
        if ((version & 0xF0) != 0) {
            throw new IOException("Unsupported OpusHead major version: " + version);
        }
        int channels = packet[9] & 0xFF;
        if (channels < 1 || channels > 2) {
            throw new IOException("Unsupported Opus channel count (only mono/stereo supported): " + channels);
        }
        int mappingFamily = packet[18] & 0xFF;
        if (mappingFamily != 0) {
            throw new IOException("Unsupported Opus channel mapping family: " + mappingFamily);
        }
        this.sourceChannels = channels;
        this.preSkip = (packet[10] & 0xFF) | ((packet[11] & 0xFF) << 8);
        this.remainingPreSkip = this.preSkip;
        short gainQ78 = (short) ((packet[16] & 0xFF) | ((packet[17] & 0xFF) << 8));
        this.outputGainDb = gainQ78 / 256.0;
        this.outputGainLinear = (float) Math.pow(10.0, this.outputGainDb / 20.0);
        try {
            this.opusDecoder = new OpusDecoder(OUTPUT_SAMPLE_RATE, channels);
        } catch (OpusException e) {
            throw new IOException("Failed to initialize Concentus OpusDecoder", e);
        }
    }

    private byte[] nextPacket() throws IOException {
        while (pendingPackets.isEmpty()) {
            if (eof) {
                return null;
            }
            if (!readNextOggPage()) {
                eof = true;
                return null;
            }
        }
        return pendingPackets.pollFirst();
    }

    private boolean readNextOggPage() throws IOException {
        if (!syncToOggCapture()) {
            return false;
        }
        byte[] headerRest = new byte[23];
        if (!readFully(input, headerRest, 0, 23)) {
            return false;
        }
        int version = headerRest[0] & 0xFF;
        if (version != 0) {
            // Corrupt page version; try resyncing on next OggS capture
            packetAssembler.reset();
            return true;
        }
        int headerType = headerRest[1] & 0xFF;
        boolean continued = (headerType & 0x01) != 0;
        int segmentCount = headerRest[22] & 0xFF;

        byte[] segmentTable = new byte[segmentCount];
        if (!readFully(input, segmentTable, 0, segmentCount)) {
            return false;
        }

        int bodySize = 0;
        for (int i = 0; i < segmentCount; i++) {
            bodySize += (segmentTable[i] & 0xFF);
        }
        byte[] body = new byte[bodySize];
        if (!readFully(input, body, 0, bodySize)) {
            return false;
        }

        if (!continued && packetAssembler.size() > 0) {
            // Discard incomplete prior packet on non-continued page boundary
            packetAssembler.reset();
        }

        int offset = 0;
        for (int i = 0; i < segmentCount; i++) {
            int segLen = segmentTable[i] & 0xFF;
            if (packetAssembler.size() + segLen > MAX_PACKET_BYTES) {
                packetAssembler.reset();
                offset += segLen;
                continue;
            }
            if (segLen > 0) {
                packetAssembler.write(body, offset, segLen);
                offset += segLen;
            }
            if (segLen < 255) {
                pendingPackets.addLast(packetAssembler.toByteArray());
                packetAssembler.reset();
            }
        }
        return true;
    }

    private boolean syncToOggCapture() throws IOException {
        int state = 0;
        while (true) {
            int b = input.read();
            if (b == -1) {
                return false;
            }
            switch (state) {
                case 0 -> state = (b == 'O') ? 1 : 0;
                case 1 -> state = (b == 'g') ? 2 : (b == 'O' ? 1 : 0);
                case 2 -> state = (b == 'g') ? 3 : (b == 'O' ? 1 : 0);
                case 3 -> {
                    if (b == 'S') {
                        return true;
                    }
                    state = (b == 'O') ? 1 : 0;
                }
                default -> state = 0;
            }
        }
    }

    private static boolean readFully(InputStream in, byte[] buf, int off, int len) throws IOException {
        int total = 0;
        while (total < len) {
            int n = in.read(buf, off + total, len - total);
            if (n == -1) {
                return false;
            }
            total += n;
        }
        return true;
    }

    private static boolean startsWithAscii(byte[] data, String ascii) {
        if (data.length < ascii.length()) {
            return false;
        }
        for (int i = 0; i < ascii.length(); i++) {
            if ((data[i] & 0xFF) != ascii.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static float clampFinite(float v) {
        if (!Float.isFinite(v)) return 0.0f;
        if (v > 1.0f) return 1.0f;
        if (v < -1.0f) return -1.0f;
        return v;
    }
}
