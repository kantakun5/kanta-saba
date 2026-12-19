package dev.fugu.companion.client.voice;

import io.github.jaredmdobson.concentus.OpusApplication;
import io.github.jaredmdobson.concentus.OpusEncoder;
import io.github.jaredmdobson.concentus.OpusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Streaming Opus/Ogg encoder for 48kHz mono voice messages (B-261).
 *
 * <p>PCM16 mono samples are framed into 20ms (960-sample) frames and encoded
 * with Concentus at about 32kbps. {@link #finish()} zero-pads a trailing
 * partial frame, then emits an Ogg stream: page 0 {@code OpusHead} (BOS,
 * pre-skip 312), page 1 {@code OpusTags} carrying the
 * {@code FUGU_WAVEFORM_v1=<base64>} user comment, then audio pages whose
 * granule positions count encoded 48kHz samples, ending with an EOS page.
 * Input beyond {@link #MAX_DURATION_MS} (30s) is truncated. Encoding is
 * deterministic: the same PCM always produces the same Ogg bytes.</p>
 */
public final class VoiceOggEncoder {

    public static final int SAMPLE_RATE = 48_000;
    public static final int MAX_DURATION_MS = 30_000;
    public static final int WAVEFORM_BINS = 64;
    public static final int FRAME_SAMPLES = 960;
    public static final int MAX_SAMPLES = MAX_DURATION_MS * SAMPLE_RATE / 1000;

    private static final int CHANNELS = 1;
    private static final int BITRATE_BPS = 32_000;
    private static final int PRE_SKIP = 312;
    private static final int SERIAL_NUMBER = 0x46554755; // "FUGU"
    private static final String VENDOR = "FuguCompanionClient";
    private static final String WAVEFORM_COMMENT_PREFIX = "FUGU_WAVEFORM_v1=";

    private static final int HEADER_BOS = 0x02;
    private static final int HEADER_EOS = 0x04;
    private static final int HEADER_CONTINUED = 0x01;
    private static final int MAX_SEGMENTS_PER_PAGE = 255;

    private static final int[] CRC_TABLE = buildCrcTable();

    public record Result(byte[] oggBytes, int durationMs, byte[] waveform, String waveformBase64) {
    }

    private record Seg(byte[] data, int offset, int length, boolean endsPacket, long granuleAtEnd) {
    }

    private final OpusEncoder encoder;
    private final byte[] encodeScratch = new byte[4096];
    private final short[] frame = new short[FRAME_SAMPLES];
    private int frameFill;

    private short[] pcmStore = new short[8192];
    private int pcmCount;

    private final List<byte[]> packets = new ArrayList<>();
    private boolean finished;
    private Result result;

    /** 48kHz mono encoder at about 32kbps with 20ms frames. */
    public VoiceOggEncoder() {
        try {
            encoder = new OpusEncoder(SAMPLE_RATE, CHANNELS, OpusApplication.OPUS_APPLICATION_AUDIO);
        } catch (OpusException e) {
            throw new IllegalStateException("Failed to initialize Opus encoder", e);
        }
        encoder.setBitrate(BITRATE_BPS);
    }

    /**
     * Adds {@code count} mono PCM16 samples ({@code pcm[0..count)}), framing
     * them into 20ms units internally. A trailing partial frame is retained
     * for the next call (or zero-padded by {@link #finish()}). Samples beyond
     * the 30 second cap are silently truncated.
     */
    public void addPcm(short[] pcm, int count) throws IOException {
        Objects.requireNonNull(pcm, "pcm");
        if (count < 0 || count > pcm.length) {
            throw new IllegalArgumentException("count out of range: " + count);
        }
        if (finished) {
            throw new IllegalStateException("VoiceOggEncoder already finished");
        }
        int offset = 0;
        int remaining = count;
        while (remaining > 0 && pcmCount < MAX_SAMPLES) {
            int n = Math.min(remaining, Math.min(FRAME_SAMPLES - frameFill, MAX_SAMPLES - pcmCount));
            ensurePcmCapacity(pcmCount + n);
            System.arraycopy(pcm, offset, pcmStore, pcmCount, n);
            System.arraycopy(pcm, offset, frame, frameFill, n);
            frameFill += n;
            pcmCount += n;
            offset += n;
            remaining -= n;
            if (frameFill == FRAME_SAMPLES) {
                encodeFrame();
            }
        }
    }

    /**
     * Zero-pads and encodes any trailing partial frame, then emits the whole
     * Ogg stream (OpusHead, OpusTags with waveform comment, audio pages ending
     * with EOS). Idempotent: later calls return the same result.
     */
    public Result finish() throws IOException {
        if (finished) {
            return result;
        }
        if (frameFill > 0) {
            Arrays.fill(frame, frameFill, FRAME_SAMPLES, (short) 0);
            encodeFrame();
        }
        long encodedSamples = (long) packets.size() * FRAME_SAMPLES;
        byte[] waveform = VoiceWaveform.fromPcm(pcmStore, pcmCount, WAVEFORM_BINS);
        String waveformBase64 = VoiceWaveform.base64(waveform);
        byte[] ogg = buildOgg(waveformBase64);
        int durationMs = (int) Math.round(encodedSamples * 1000.0 / SAMPLE_RATE);
        result = new Result(ogg, durationMs, waveform, waveformBase64);
        finished = true;
        return result;
    }

    /** Convenience one-shot encode of a complete PCM buffer (tests/CLI). */
    public static Result encodeAll(short[] pcm) throws IOException {
        Objects.requireNonNull(pcm, "pcm");
        VoiceOggEncoder encoder = new VoiceOggEncoder();
        encoder.addPcm(pcm, pcm.length);
        return encoder.finish();
    }

    private void encodeFrame() throws IOException {
        int len;
        try {
            len = encoder.encode(frame, 0, FRAME_SAMPLES, encodeScratch, 0, encodeScratch.length);
        } catch (OpusException e) {
            throw new IOException("Opus encode failed", e);
        }
        if (len < 0) {
            throw new IOException("Opus encode failed: " + len);
        }
        packets.add(Arrays.copyOf(encodeScratch, len));
        frameFill = 0;
        Arrays.fill(frame, (short) 0);
    }

    private void ensurePcmCapacity(int needed) {
        if (needed <= pcmStore.length) {
            return;
        }
        int cap = pcmStore.length;
        while (cap < needed) {
            cap = Math.min(MAX_SAMPLES, cap * 2);
        }
        pcmStore = Arrays.copyOf(pcmStore, cap);
    }

    private byte[] buildOgg(String waveformBase64) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int seq = 0;

        // Page 0: OpusHead (BOS only on this page).
        byte[] head = opusHeadPacket();
        seq = writePacketPages(out, seq, List.of(new Seg(head, 0, head.length, true, 0L)),
                true, false);

        // Page 1: OpusTags. EOS here too when there is no audio at all.
        byte[] tags = opusTagsPacket(waveformBase64);
        seq = writePacketPages(out, seq, segmentsOf(List.of(tags), List.of(0L)),
                false, packets.isEmpty());

        // Audio pages: granule position counts encoded samples per packet end.
        if (!packets.isEmpty()) {
            List<Long> granules = new ArrayList<>(packets.size());
            for (int i = 0; i < packets.size(); i++) {
                granules.add((long) (i + 1) * FRAME_SAMPLES);
            }
            seq = writePacketPages(out, seq, segmentsOf(packets, granules), false, true);
        }
        return out.toByteArray();
    }

    /** Flattens packets into Ogg segments (255-byte lacing) with end-of-packet granules. */
    private static List<Seg> segmentsOf(List<byte[]> packets, List<Long> granuleAtEnd) {
        List<Seg> segs = new ArrayList<>();
        for (int p = 0; p < packets.size(); p++) {
            byte[] packet = packets.get(p);
            long granule = granuleAtEnd.get(p);
            if (packet.length == 0) {
                segs.add(new Seg(packet, 0, 0, true, granule));
                continue;
            }
            int offset = 0;
            int remaining = packet.length;
            while (remaining >= 255) {
                segs.add(new Seg(packet, offset, 255, false, -1L));
                offset += 255;
                remaining -= 255;
            }
            segs.add(new Seg(packet, offset, remaining, true, granule));
        }
        return segs;
    }

    /**
     * Writes segments into Ogg pages of at most 255 segments. Spanning packets
     * use the continuation flag and a granule of -1 on pages that end
     * mid-packet. Returns the next page sequence number.
     */
    private static int writePacketPages(ByteArrayOutputStream out, int seq, List<Seg> segs,
                                        boolean bosFirstPage, boolean eosLastPage) throws IOException {
        if (segs.isEmpty()) {
            return seq;
        }
        boolean startsContinued = false;
        int pos = 0;
        while (pos < segs.size()) {
            int end = Math.min(segs.size(), pos + MAX_SEGMENTS_PER_PAGE);
            long granule = -1L;
            for (int i = pos; i < end; i++) {
                if (segs.get(i).endsPacket()) {
                    granule = segs.get(i).granuleAtEnd();
                }
            }
            boolean lastPage = end == segs.size();
            int flags = 0;
            if (bosFirstPage && pos == 0) {
                flags |= HEADER_BOS;
            }
            if (startsContinued) {
                flags |= HEADER_CONTINUED;
            }
            if (eosLastPage && lastPage) {
                flags |= HEADER_EOS;
            }
            writeOggPage(out, flags, granule, SERIAL_NUMBER, seq++, segs.subList(pos, end));
            startsContinued = !segs.get(end - 1).endsPacket();
            pos = end;
        }
        return seq;
    }

    private static void writeOggPage(ByteArrayOutputStream out, int headerType, long granule,
                                     int serial, int pageSeq, List<Seg> segs) throws IOException {
        int bodySize = 0;
        for (Seg seg : segs) {
            bodySize += seg.length();
        }
        ByteBuffer header = ByteBuffer.allocate(27 + segs.size() + bodySize).order(ByteOrder.LITTLE_ENDIAN);
        header.put("OggS".getBytes(StandardCharsets.US_ASCII));
        header.put((byte) 0); // stream structure version
        header.put((byte) headerType);
        header.putLong(granule);
        header.putInt(serial);
        header.putInt(pageSeq);
        header.putInt(0); // CRC placeholder, patched below
        header.put((byte) segs.size());
        for (Seg seg : segs) {
            header.put((byte) seg.length());
        }
        for (Seg seg : segs) {
            header.put(seg.data(), seg.offset(), seg.length());
        }
        byte[] page = header.array();
        int crc = oggCrc(page, 0, page.length);
        page[22] = (byte) crc;
        page[23] = (byte) (crc >>> 8);
        page[24] = (byte) (crc >>> 16);
        page[25] = (byte) (crc >>> 24);
        out.write(page);
    }

    /** Ogg CRC-32: polynomial 0x04C11DB7, init 0, no reflection, no final XOR. */
    static int oggCrc(byte[] data, int offset, int length) {
        int crc = 0;
        for (int i = offset; i < offset + length; i++) {
            crc = (crc << 8) ^ CRC_TABLE[((crc >>> 24) & 0xFF) ^ (data[i] & 0xFF)];
        }
        return crc;
    }

    private static int[] buildCrcTable() {
        int[] table = new int[256];
        for (int i = 0; i < 256; i++) {
            int crc = i << 24;
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc & 0x8000_0000) != 0 ? (crc << 1) ^ 0x04C11DB7 : crc << 1;
            }
            table[i] = crc;
        }
        return table;
    }

    private static byte[] opusHeadPacket() {
        ByteBuffer head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN);
        head.put("OpusHead".getBytes(StandardCharsets.US_ASCII));
        head.put((byte) 1); // version
        head.put((byte) CHANNELS);
        head.putShort((short) PRE_SKIP);
        head.putInt(SAMPLE_RATE); // input sample rate
        head.putShort((short) 0); // output gain (Q7.8)
        head.put((byte) 0); // channel mapping family
        return head.array();
    }

    private static byte[] opusTagsPacket(String waveformBase64) {
        byte[] vendor = VENDOR.getBytes(StandardCharsets.UTF_8);
        byte[] comment = (WAVEFORM_COMMENT_PREFIX + waveformBase64).getBytes(StandardCharsets.UTF_8);
        ByteBuffer tags = ByteBuffer.allocate(8 + 4 + vendor.length + 4 + 4 + comment.length)
                .order(ByteOrder.LITTLE_ENDIAN);
        tags.put("OpusTags".getBytes(StandardCharsets.US_ASCII));
        tags.putInt(vendor.length);
        tags.put(vendor);
        tags.putInt(1);
        tags.putInt(comment.length);
        tags.put(comment);
        return tags.array();
    }
}
