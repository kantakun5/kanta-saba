package dev.fugu.companion.client.voice;

import dev.fugu.jukebox.core.dsp.OggOpusDecoder;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class VoiceOggEncoderTest {

    private static short[] sine(int samples, double amplitude, double freqHz) {
        short[] pcm = new short[samples];
        for (int i = 0; i < samples; i++) {
            double t = (double) i / VoiceOggEncoder.SAMPLE_RATE;
            pcm[i] = (short) Math.round(amplitude * 32767.0 * Math.sin(2.0 * Math.PI * freqHz * t));
        }
        return pcm;
    }

    private static double rms(float[] stereo, int fromFrame, int toFrame) {
        double sum = 0.0;
        int n = 0;
        for (int i = fromFrame; i < toFrame; i++) {
            double v = stereo[i * 2];
            sum += v * v;
            n++;
        }
        return n == 0 ? 0.0 : Math.sqrt(sum / n);
    }

    @Test
    void roundTripsThroughOggOpusDecoder() throws Exception {
        short[] pcm = sine(24_000, 0.5, 440.0); // 0.5 s = 25 frames
        VoiceOggEncoder.Result r = VoiceOggEncoder.encodeAll(pcm);

        assertEquals(500, r.durationMs());
        assertEquals(VoiceOggEncoder.WAVEFORM_BINS, r.waveform().length);
        assertArrayEquals(r.waveform(), Base64.getDecoder().decode(r.waveformBase64()));
        assertTrue(r.waveformBase64().length() <= 128);
        boolean anyWave = false;
        for (byte b : r.waveform()) {
            anyWave |= (b & 0xFF) != 0;
        }
        assertTrue(anyWave, "sine waveform must be non-zero");

        float[] decoded = OggOpusDecoder.decodeAll(r.oggBytes());
        // 24_000 encoded samples minus 312 pre-skip, mono upmixed to stereo floats.
        assertEquals((24_000 - 312) * 2, decoded.length);
        int frames = decoded.length / 2;
        assertTrue(rms(decoded, 0, frames) > 0.1, "decoded audio must be non-silent");
        assertTrue(rms(decoded, frames - 1000, frames) > 0.05, "tail must remain non-silent");
        for (float v : decoded) {
            assertTrue(Float.isFinite(v));
        }
        assertEquals(decoded[0], decoded[1], 1e-7f, "mono must upmix L == R");
    }

    @Test
    void silenceWaveformIsAllZeroAndDecodesSilent() throws Exception {
        VoiceOggEncoder.Result r = VoiceOggEncoder.encodeAll(new short[4800]);
        assertEquals(100, r.durationMs());
        for (byte b : r.waveform()) {
            assertEquals(0, b & 0xFF);
        }
        float[] decoded = OggOpusDecoder.decodeAll(r.oggBytes());
        assertEquals((4800 - 312) * 2, decoded.length);
        assertTrue(rms(decoded, 0, decoded.length / 2) < 1e-4);
    }

    @Test
    void encodingIsDeterministicAndChunkingDoesNotMatter() throws Exception {
        short[] pcm = sine(10_000, 0.4, 330.0); // not a frame multiple on purpose
        VoiceOggEncoder.Result a = VoiceOggEncoder.encodeAll(pcm);
        VoiceOggEncoder.Result b = VoiceOggEncoder.encodeAll(pcm);
        assertArrayEquals(a.oggBytes(), b.oggBytes());
        assertEquals(a.durationMs(), b.durationMs());

        // Feed the same PCM in irregular chunks (each addPcm reads the first
        // `count` samples of the slice passed) and expect identical bytes.
        VoiceOggEncoder sliced = new VoiceOggEncoder();
        int[] chunkSizes = {1, 959, 960, 481, 3000, 13, 4586};
        int pos = 0;
        for (int size : chunkSizes) {
            int n = Math.min(size, pcm.length - pos);
            short[] slice = new short[n];
            System.arraycopy(pcm, pos, slice, 0, n);
            sliced.addPcm(slice, n);
            pos += n;
        }
        assertEquals(pcm.length, pos);
        assertArrayEquals(a.oggBytes(), sliced.finish().oggBytes(),
                "chunked addPcm must produce identical bytes (partial frames retained)");
    }

    @Test
    void partialFinalFrameIsZeroPadded() throws Exception {
        short[] pcm = sine(1000, 0.5, 440.0);
        VoiceOggEncoder.Result r = VoiceOggEncoder.encodeAll(pcm);
        // 2 frames of 960 = 1920 samples = 40ms.
        assertEquals(40, r.durationMs());
        float[] decoded = OggOpusDecoder.decodeAll(r.oggBytes());
        assertEquals((1920 - 312) * 2, decoded.length);
    }

    @Test
    void truncatesAtThirtySeconds() throws Exception {
        int total = VoiceOggEncoder.MAX_SAMPLES + 48_000; // 31 s
        short[] pcm = sine(total, 0.3, 220.0);
        VoiceOggEncoder.Result r = VoiceOggEncoder.encodeAll(pcm);
        assertEquals(VoiceOggEncoder.MAX_DURATION_MS, r.durationMs());
        assertTrue(r.oggBytes().length < 512 * 1024, "ogg must stay under 512KB");

        List<Page> pages = parsePages(r.oggBytes());
        Page last = pages.get(pages.size() - 1);
        assertEquals(VoiceOggEncoder.MAX_SAMPLES, last.granule);
        assertTrue((last.headerType & 0x04) != 0, "last page must be EOS");
    }

    @Test
    void emptyInputProducesValidHeadAndTagsOnlyStream() throws Exception {
        VoiceOggEncoder.Result r = VoiceOggEncoder.encodeAll(new short[0]);
        assertEquals(0, r.durationMs());
        assertEquals(88, r.waveformBase64().length()); // 64 zero bytes
        List<Page> pages = parsePages(r.oggBytes());
        assertEquals(2, pages.size());
        assertTrue((pages.get(1).headerType & 0x04) != 0, "tags page is EOS when no audio");
        assertEquals(0, OggOpusDecoder.decodeAll(r.oggBytes()).length);
    }

    @Test
    void oggPageStructureCrcAndHeadersAreValid() throws Exception {
        short[] pcm = sine(11_520, 0.5, 440.0); // 12 frames = 240ms
        VoiceOggEncoder.Result r = VoiceOggEncoder.encodeAll(pcm);
        assertEquals(240, r.durationMs());

        List<Page> pages = parsePages(r.oggBytes());
        assertTrue(pages.size() >= 3);
        int serial = pages.get(0).serial;
        for (int i = 0; i < pages.size(); i++) {
            Page p = pages.get(i);
            assertEquals(serial, p.serial, "all pages share the serial");
            assertEquals(i, p.sequence, "page sequences must be consecutive");
            assertEquals(0, p.version);
            assertTrue(p.crcOk, "page " + i + " CRC must verify");
            if (i > 0) {
                assertTrue((p.headerType & 0x02) == 0, "BOS only on first page");
            }
            if (i < pages.size() - 1) {
                assertTrue((p.headerType & 0x04) == 0, "EOS only on last page");
            }
        }
        assertTrue((pages.get(0).headerType & 0x02) != 0, "first page must be BOS");

        // OpusHead body layout (RFC 7845).
        byte[] head = pages.get(0).body;
        assertTrue(new String(head, StandardCharsets.US_ASCII).startsWith("OpusHead"));
        assertEquals(1, head[8] & 0xFF);
        assertEquals(1, head[9] & 0xFF, "mono");
        assertEquals(312, (head[10] & 0xFF) | ((head[11] & 0xFF) << 8), "pre-skip");
        assertEquals(48_000, ByteBuffer.wrap(head, 12, 4).order(ByteOrder.LITTLE_ENDIAN).getInt());
        assertEquals(0, (head[16] & 0xFF) | ((head[17] & 0xFF) << 8), "gain");
        assertEquals(0, head[18] & 0xFF, "mapping family");

        // OpusTags body: vendor + FUGU_WAVEFORM_v1 comment round-trips to the waveform.
        byte[] tags = pages.get(1).body;
        assertTrue(new String(tags, StandardCharsets.US_ASCII).startsWith("OpusTags"));
        ByteBuffer tb = ByteBuffer.wrap(tags).order(ByteOrder.LITTLE_ENDIAN);
        tb.position(8);
        int vendorLen = tb.getInt();
        tb.position(12 + vendorLen);
        int comments = tb.getInt();
        assertEquals(1, comments);
        int commentLen = tb.getInt();
        byte[] comment = new byte[commentLen];
        tb.get(comment);
        String commentStr = new String(comment, StandardCharsets.UTF_8);
        assertTrue(commentStr.startsWith("FUGU_WAVEFORM_v1="));
        assertArrayEquals(r.waveform(),
                Base64.getDecoder().decode(commentStr.substring("FUGU_WAVEFORM_v1=".length())));

        Page last = pages.get(pages.size() - 1);
        assertTrue((last.headerType & 0x04) != 0);
        assertEquals(11_520, last.granule);
        assertEquals(240, Math.round(last.granule * 1000.0 / 48_000));
    }

    @Test
    void finishIsIdempotentAndRejectsLateAudio() throws Exception {
        VoiceOggEncoder enc = new VoiceOggEncoder();
        enc.addPcm(sine(960, 0.4, 440.0), 960);
        VoiceOggEncoder.Result first = enc.finish();
        assertSame(first, enc.finish());
        assertThrows(IllegalStateException.class, () -> enc.addPcm(new short[960], 960));
    }

    @Test
    void rejectsInvalidArguments() {
        VoiceOggEncoder enc = new VoiceOggEncoder();
        assertThrows(IllegalArgumentException.class, () -> enc.addPcm(new short[4], 5));
        assertThrows(IllegalArgumentException.class, () -> enc.addPcm(new short[4], -1));
        assertThrows(NullPointerException.class, () -> enc.addPcm(null, 0));
        assertThrows(NullPointerException.class, () -> VoiceOggEncoder.encodeAll(null));
    }

    // --- Independent Ogg re-parse (validates capture, fields and CRC from scratch) ---

    private record Page(int version, int headerType, long granule, int serial, int sequence,
                        boolean crcOk, byte[] body) {
    }

    private static int[] crcTable() {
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

    private static List<Page> parsePages(byte[] ogg) {
        int[] table = crcTable();
        List<Page> pages = new ArrayList<>();
        int pos = 0;
        while (pos < ogg.length) {
            assertTrue(pos + 27 <= ogg.length, "truncated page header");
            assertEquals("OggS", new String(ogg, pos, 4, StandardCharsets.US_ASCII));
            ByteBuffer h = ByteBuffer.wrap(ogg).order(ByteOrder.LITTLE_ENDIAN);
            int version = ogg[pos + 4] & 0xFF;
            int headerType = ogg[pos + 5] & 0xFF;
            long granule = h.getLong(pos + 6);
            int serial = h.getInt(pos + 14);
            int sequence = h.getInt(pos + 18);
            int storedCrc = h.getInt(pos + 22);
            int segCount = ogg[pos + 26] & 0xFF;
            int bodySize = 0;
            for (int i = 0; i < segCount; i++) {
                bodySize += ogg[pos + 27 + i] & 0xFF;
            }
            int pageLen = 27 + segCount + bodySize;
            assertTrue(pos + pageLen <= ogg.length, "truncated page body");
            byte[] pageBytes = new byte[pageLen];
            System.arraycopy(ogg, pos, pageBytes, 0, pageLen);
            pageBytes[22] = pageBytes[23] = pageBytes[24] = pageBytes[25] = 0;
            int crc = 0;
            for (byte b : pageBytes) {
                crc = (crc << 8) ^ table[((crc >>> 24) & 0xFF) ^ (b & 0xFF)];
            }
            byte[] body = new byte[bodySize];
            System.arraycopy(ogg, pos + 27 + segCount, body, 0, bodySize);
            pages.add(new Page(version, headerType, granule, serial, sequence, crc == storedCrc, body));
            pos += pageLen;
        }
        return pages;
    }
}
