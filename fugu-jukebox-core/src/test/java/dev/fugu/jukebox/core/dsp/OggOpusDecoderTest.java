package dev.fugu.jukebox.core.dsp;

import io.github.jaredmdobson.concentus.OpusApplication;
import io.github.jaredmdobson.concentus.OpusEncoder;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OggOpusDecoderTest {

    @Test
    void decodesSyntheticStereoOggOpusStreamWithPreSkipAndFiniteAudio() throws Exception {
        int sampleRate = 48_000;
        int channels = 2;
        int frameSize = 960; // 20ms
        int frameCount = 12;
        int preSkip = 312;

        OpusEncoder encoder = new OpusEncoder(sampleRate, channels, OpusApplication.OPUS_APPLICATION_AUDIO);
        encoder.setBitrate(128_000);

        List<byte[]> opusPackets = new ArrayList<>();
        short[] pcm = new short[frameSize * channels];
        byte[] encodedBuf = new byte[4000];
        for (int f = 0; f < frameCount; f++) {
            for (int i = 0; i < frameSize; i++) {
                double t = (double) (f * frameSize + i) / sampleRate;
                pcm[i * 2] = (short) Math.round(0.5 * 32767.0 * Math.sin(2.0 * Math.PI * 440.0 * t));
                pcm[i * 2 + 1] = (short) Math.round(0.35 * 32767.0 * Math.sin(2.0 * Math.PI * 880.0 * t));
            }
            int len = encoder.encode(pcm, 0, frameSize, encodedBuf, 0, encodedBuf.length);
            assertTrue(len > 0);
            byte[] pkt = new byte[len];
            System.arraycopy(encodedBuf, 0, pkt, 0, len);
            opusPackets.add(pkt);
        }

        byte[] ogg = buildOggOpus(channels, preSkip, opusPackets, true);
        float[] decoded;
        try (OggOpusDecoder decoder = new OggOpusDecoder(new ByteArrayInputStream(ogg))) {
            List<float[]> chunks = new ArrayList<>();
            int totalFloats = 0;
            float[] chunk;
            while ((chunk = decoder.decodeNextFrame()) != null) {
                chunks.add(chunk);
                totalFloats += chunk.length;
            }
            assertEquals(48_000, decoder.getSampleRate());
            assertEquals(2, decoder.getSourceChannels());
            assertEquals(preSkip, decoder.getPreSkip());
            decoded = new float[totalFloats];
            int pos = 0;
            for (float[] c : chunks) {
                System.arraycopy(c, 0, decoded, pos, c.length);
                pos += c.length;
            }
        }

        int expectedStereoFrames = frameCount * frameSize - preSkip;
        assertEquals(expectedStereoFrames * 2, decoded.length);

        double sumSqL = 0.0;
        double sumSqR = 0.0;
        double sumDiffSq = 0.0;
        for (int i = 0; i < expectedStereoFrames; i++) {
            float l = decoded[i * 2];
            float r = decoded[i * 2 + 1];
            assertTrue(Float.isFinite(l) && Float.isFinite(r));
            assertTrue(Math.abs(l) <= 1.0f && Math.abs(r) <= 1.0f);
            sumSqL += l * l;
            sumSqR += r * r;
            double d = l - r;
            sumDiffSq += d * d;
        }
        double rmsL = Math.sqrt(sumSqL / expectedStereoFrames);
        double rmsR = Math.sqrt(sumSqR / expectedStereoFrames);
        double rmsDiff = Math.sqrt(sumDiffSq / expectedStereoFrames);
        assertTrue(rmsL > 0.15, "Left channel should contain decoded 440Hz sine, rms=" + rmsL);
        assertTrue(rmsR > 0.10, "Right channel should contain decoded 880Hz sine, rms=" + rmsR);
        assertTrue(rmsDiff > 0.10, "Stereo separation must be preserved, rmsDiff=" + rmsDiff);
    }

    @Test
    void decodesMonoOpusAndUpmixesCleanlyToStereo() throws Exception {
        int sampleRate = 48_000;
        int frameSize = 960;
        int frameCount = 6;
        OpusEncoder encoder = new OpusEncoder(sampleRate, 1, OpusApplication.OPUS_APPLICATION_AUDIO);
        encoder.setBitrate(64_000);

        List<byte[]> packets = new ArrayList<>();
        short[] pcm = new short[frameSize];
        byte[] encodedBuf = new byte[4000];
        for (int f = 0; f < frameCount; f++) {
            for (int i = 0; i < frameSize; i++) {
                double t = (double) (f * frameSize + i) / sampleRate;
                pcm[i] = (short) Math.round(0.4 * 32767.0 * Math.sin(2.0 * Math.PI * 500.0 * t));
            }
            int len = encoder.encode(pcm, 0, frameSize, encodedBuf, 0, encodedBuf.length);
            byte[] pkt = new byte[len];
            System.arraycopy(encodedBuf, 0, pkt, 0, len);
            packets.add(pkt);
        }

        byte[] ogg = buildOggOpus(1, 0, packets, false);
        float[] decoded = OggOpusDecoder.decodeAll(ogg);
        assertEquals(frameCount * frameSize * 2, decoded.length);
        double sumSq = 0.0;
        for (int i = 0; i < frameCount * frameSize; i++) {
            assertEquals(decoded[i * 2], decoded[i * 2 + 1], 1e-7f, "Mono upmix must have L == R");
            sumSq += decoded[i * 2] * decoded[i * 2];
        }
        assertTrue(Math.sqrt(sumSq / (frameCount * frameSize)) > 0.1);
    }

    @Test
    void handlesEmptyStreamAndInvalidHeaderCleanly() throws IOException {
        float[] empty = OggOpusDecoder.decodeAll(new byte[0]);
        assertEquals(0, empty.length);

        // Invalid non-OpusHead BOS packet should throw IOException cleanly
        ByteArrayOutputStream bad = new ByteArrayOutputStream();
        writeOggPage(bad, 0x02, 0L, 1, 0, List.of("NotOpusHead1234567890".getBytes(StandardCharsets.US_ASCII)));
        assertThrows(IOException.class, () -> OggOpusDecoder.decodeAll(bad.toByteArray()));
    }

    private static byte[] buildOggOpus(int channels, int preSkip, List<byte[]> audioPackets, boolean testSpanningPage)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int serial = 0x12345678;
        int seq = 0;

        // Page 0: OpusHead (BOS)
        ByteBuffer head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN);
        head.put("OpusHead".getBytes(StandardCharsets.US_ASCII));
        head.put((byte) 1); // version
        head.put((byte) channels);
        head.putShort((short) preSkip);
        head.putInt(48_000); // input sample rate
        head.putShort((short) 0); // output gain
        head.put((byte) 0); // mapping family
        writeOggPage(out, 0x02, 0L, serial, seq++, List.of(head.array()));

        // Page 1: OpusTags
        byte[] vendor = "fugu-test".getBytes(StandardCharsets.UTF_8);
        ByteBuffer tags = ByteBuffer.allocate(8 + 4 + vendor.length + 4).order(ByteOrder.LITTLE_ENDIAN);
        tags.put("OpusTags".getBytes(StandardCharsets.US_ASCII));
        tags.putInt(vendor.length);
        tags.put(vendor);
        tags.putInt(0);
        writeOggPage(out, 0x00, 0L, serial, seq++, List.of(tags.array()));

        // Audio pages
        long granule = 0L;
        for (int i = 0; i < audioPackets.size(); i++) {
            byte[] pkt = audioPackets.get(i);
            granule += 960;
            boolean isLast = (i == audioPackets.size() - 1);
            if (testSpanningPage && i == 2 && pkt.length > 260) {
                // Split packet across 2 Ogg pages to exercise continued-packet lacing!
                writeSpanningOggPages(out, serial, seq, pkt, granule, isLast);
                seq += 2;
            } else {
                writeOggPage(out, isLast ? 0x04 : 0x00, granule, serial, seq++, List.of(pkt));
            }
        }
        return out.toByteArray();
    }

    private static void writeSpanningOggPages(
            ByteArrayOutputStream out,
            int serial,
            int startSeq,
            byte[] pkt,
            long granule,
            boolean isLast
    ) throws IOException {
        // First page contains first 255 bytes with lacing value 255 (no terminating <255 segment)
        byte[] part1 = new byte[255];
        System.arraycopy(pkt, 0, part1, 0, 255);
        writeRawOggPage(out, 0x00, -1L, serial, startSeq, new byte[]{(byte) 255}, part1);

        // Second page has continued flag (0x01) + remaining bytes
        int rem = pkt.length - 255;
        byte[] part2 = new byte[rem];
        System.arraycopy(pkt, 255, part2, 0, rem);
        ByteArrayOutputStream lacing = new ByteArrayOutputStream();
        int left = rem;
        while (left >= 255) {
            lacing.write(255);
            left -= 255;
        }
        lacing.write(left);
        int flags = 0x01 | (isLast ? 0x04 : 0x00);
        writeRawOggPage(out, flags, granule, serial, startSeq + 1, lacing.toByteArray(), part2);
    }

    private static void writeOggPage(
            ByteArrayOutputStream out,
            int headerType,
            long granule,
            int serial,
            int pageSeq,
            List<byte[]> packets
    ) throws IOException {
        ByteArrayOutputStream lacing = new ByteArrayOutputStream();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (byte[] pkt : packets) {
            int rem = pkt.length;
            while (rem >= 255) {
                lacing.write(255);
                rem -= 255;
            }
            lacing.write(rem);
            body.write(pkt);
        }
        writeRawOggPage(out, headerType, granule, serial, pageSeq, lacing.toByteArray(), body.toByteArray());
    }

    private static void writeRawOggPage(
            ByteArrayOutputStream out,
            int headerType,
            long granule,
            int serial,
            int pageSeq,
            byte[] lacing,
            byte[] body
    ) throws IOException {
        ByteBuffer header = ByteBuffer.allocate(27).order(ByteOrder.LITTLE_ENDIAN);
        header.put("OggS".getBytes(StandardCharsets.US_ASCII));
        header.put((byte) 0);
        header.put((byte) headerType);
        header.putLong(granule);
        header.putInt(serial);
        header.putInt(pageSeq);
        header.putInt(0); // CRC placeholder (not required by demuxer)
        header.put((byte) lacing.length);
        out.write(header.array());
        out.write(lacing);
        out.write(body);
    }
}
