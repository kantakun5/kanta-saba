package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-261 voice fixtures: builds real Ogg pages with an independent bitwise Ogg CRC. */
final class VoiceOggFixtures {
    private VoiceOggFixtures() {}

    static byte[] opusHead() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("OpusHead".getBytes(StandardCharsets.US_ASCII));
        out.write(1); // version
        out.write(1); // channels (mono)
        writeLe16(out, 0); // pre-skip
        writeLe32(out, 48_000); // input sample rate
        writeLe16(out, 0); // output gain
        out.write(0); // channel mapping family
        return out.toByteArray();
    }

    static byte[] opusTags(List<String> comments) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("OpusTags".getBytes(StandardCharsets.US_ASCII));
        byte[] vendor = "fugu-test".getBytes(StandardCharsets.UTF_8);
        writeLe32(out, vendor.length);
        out.writeBytes(vendor);
        writeLe32(out, comments.size());
        for (String comment : comments) {
            byte[] bytes = comment.getBytes(StandardCharsets.US_ASCII);
            writeLe32(out, bytes.length);
            out.writeBytes(bytes);
        }
        return out.toByteArray();
    }

    static byte[] page(byte[] packet, long granule, int headerType, int sequence) {
        List<Integer> lacing = new ArrayList<>();
        int remaining = packet.length;
        while (remaining >= 255) {
            lacing.add(255);
            remaining -= 255;
        }
        lacing.add(remaining);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("OggS".getBytes(StandardCharsets.US_ASCII));
        out.write(0); // version
        out.write(headerType);
        writeLe64(out, granule);
        writeLe32(out, 42); // serial
        writeLe32(out, sequence);
        writeLe32(out, 0); // CRC placeholder
        out.write(lacing.size());
        for (int segment : lacing) {
            out.write(segment);
        }
        out.writeBytes(packet);
        byte[] page = out.toByteArray();
        int crc = oggCrc(page);
        page[22] = (byte) crc;
        page[23] = (byte) (crc >>> 8);
        page[24] = (byte) (crc >>> 16);
        page[25] = (byte) (crc >>> 24);
        return page;
    }

    /** Head (+ optional Tags) + one dummy audio packet ending at {@code audioGranule}. */
    static byte[] stream(long audioGranule, List<String> comments) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(page(opusHead(), 0L, 0x02, 0));
        int seq = 1;
        if (comments != null) {
            out.writeBytes(page(opusTags(comments), 0L, 0, seq++));
        }
        byte[] audio = new byte[20];
        for (int i = 0; i < audio.length; i++) {
            audio[i] = (byte) (0x40 + i);
        }
        out.writeBytes(page(audio, audioGranule, 0x04, seq));
        return out.toByteArray();
    }

    static byte[] streamWithWaveform(byte[] waveform64, long audioGranule) {
        List<String> comments =
                waveform64 == null
                        ? List.of("other=1")
                        : List.of(
                                VoiceOggParser.WAVEFORM_COMMENT_PREFIX
                                        + Base64.getEncoder().encodeToString(waveform64));
        return stream(audioGranule, comments);
    }

    /** Valid multi-page stream whose total size exceeds the 512 KiB voice cap. */
    static byte[] oversizedStream() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(page(opusHead(), 0L, 0x02, 0));
        out.writeBytes(page(opusTags(List.of()), 0L, 0, 1));
        int seq = 2;
        long granule = 0L;
        byte[] chunk = new byte[60_000];
        for (int i = 0; i < chunk.length; i++) {
            chunk[i] = (byte) 'a';
        }
        while (out.size() <= InspectService.MAX_VOICE_BYTES) {
            granule += 2_880L;
            out.writeBytes(page(chunk, granule, 0, seq++));
        }
        return out.toByteArray();
    }

    private static int pageLengthForPacket(int packetLength) {
        return 27 + (packetLength / 255 + 1) + packetLength;
    }

    /**
     * Valid stream of exactly {@code targetBytes}: head/tags pages, filler audio pages
     * (payload tuned per page, at most 255 Ogg segments), and a final audio page ending
     * at granule 48000 (1000 ms). Page lengths skipped at segment boundaries are split
     * across two pages so every target size is reachable.
     */
    static byte[] exactSizeStream(int targetBytes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(page(opusHead(), 0L, 0x02, 0));
        out.writeBytes(page(opusTags(List.of()), 0L, 0, 1));
        byte[] tail = page(new byte[20], 48_000L, 0x04, 999);
        int remaining = targetBytes - out.size() - tail.length;
        int seq = 2;
        while (remaining > 0) {
            int desired = Math.min(remaining, 65_306);
            if (remaining > 65_306 && remaining - desired < 28) {
                desired = remaining - 28;
            }
            int payload = payloadForPageLength(desired);
            if (payload < 0) {
                if (desired == remaining && remaining > 28) {
                    desired = remaining - 28;
                    payload = payloadForPageLength(desired);
                    if (payload < 0) {
                        desired--;
                        payload = payloadForPageLength(desired);
                    }
                } else {
                    desired--;
                    payload = payloadForPageLength(desired);
                }
            }
            if (payload < 0 || desired < 28) {
                throw new IllegalArgumentException("cannot build exact-size stream for " + targetBytes);
            }
            out.writeBytes(page(new byte[payload], 48_000L, 0, seq++));
            remaining -= desired;
        }
        out.writeBytes(tail);
        if (out.size() != targetBytes) {
            throw new IllegalStateException("exact size mismatch: " + out.size() + " != " + targetBytes);
        }
        return out.toByteArray();
    }

    private static int payloadForPageLength(int pageLength) {
        for (int payload = Math.max(0, pageLength - 282); payload <= pageLength - 28; payload++) {
            if (pageLengthForPacket(payload) == pageLength) {
                return payload;
            }
        }
        return -1;
    }

    /**
     * OpusTags packet whose first comment is the 5-byte {@code FUGU_} and whose second
     * comment length field is the ASCII bytes {@code WAVE} followed by {@code FORM_v1=}:
     * bytes spanning the boundary spell the waveform prefix. The second length value is
     * huge, so a correctly bounded parser reports the packet malformed (empty) instead
     * of matching the prefix across the comment boundary.
     */
    static byte[] boundarySpanningTagsPacket() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("OpusTags".getBytes(StandardCharsets.US_ASCII));
        writeLe32(out, 0); // vendor length
        writeLe32(out, 2); // comment count
        byte[] first = "FUGU_".getBytes(StandardCharsets.US_ASCII);
        writeLe32(out, first.length);
        out.writeBytes(first);
        out.writeBytes("WAVE".getBytes(StandardCharsets.US_ASCII)); // fake length field
        out.writeBytes("FORM_v1=AAAA".getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }

    static byte[] knownWaveform() {
        byte[] waveform = new byte[VoiceOggParser.WAVEFORM_BYTES];
        for (int i = 0; i < waveform.length; i++) {
            waveform[i] = (byte) i;
        }
        return waveform;
    }

    static int oggCrc(byte[] data) {
        int crc = 0;
        for (byte b : data) {
            crc ^= (b & 0xFF) << 24;
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc & 0x80000000) != 0 ? (crc << 1) ^ 0x04C11DB7 : crc << 1;
            }
        }
        return crc;
    }

    private static void writeLe16(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
    }

    private static void writeLe32(ByteArrayOutputStream out, long value) {
        out.write((int) (value & 0xFF));
        out.write((int) ((value >>> 8) & 0xFF));
        out.write((int) ((value >>> 16) & 0xFF));
        out.write((int) ((value >>> 24) & 0xFF));
    }

    private static void writeLe64(ByteArrayOutputStream out, long value) {
        for (int i = 0; i < 8; i++) {
            out.write((int) ((value >>> (8 * i)) & 0xFF));
        }
    }
}

class VoiceOggParserTest {
    private final InspectService inspect = new InspectService(InspectService.DEFAULT_MAX_BYTES);

    @Test
    void parsesDurationFromLastGranule() {
        byte[] ogg = VoiceOggFixtures.stream(576_000L, List.of());
        VoiceOggParser.Info info = VoiceOggParser.parse(ogg).orElseThrow();
        assertEquals(12_000L, info.durationMs());
    }

    @Test
    void durationRoundsToNearestMillisecond() {
        assertEquals(21L, VoiceOggParser.parse(VoiceOggFixtures.stream(1_000L, List.of())).orElseThrow().durationMs());
        assertEquals(15L, VoiceOggParser.parse(VoiceOggFixtures.stream(720L, List.of())).orElseThrow().durationMs());
    }

    @Test
    void trailingMinusOneGranulePageKeepsLastPositiveGranule() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(VoiceOggFixtures.page(VoiceOggFixtures.opusHead(), 0L, 0x02, 0));
        out.writeBytes(VoiceOggFixtures.page(VoiceOggFixtures.opusTags(List.of()), 0L, 0, 1));
        out.writeBytes(VoiceOggFixtures.page(new byte[] {1, 2, 3}, 48_000L, 0, 2));
        out.writeBytes(VoiceOggFixtures.page(new byte[] {9}, -1L, 0x04, 3));
        assertEquals(1_000L, VoiceOggParser.parse(out.toByteArray()).orElseThrow().durationMs());
    }

    @Test
    void extractsWaveformComment() {
        byte[] waveform = VoiceOggFixtures.knownWaveform();
        byte[] ogg = VoiceOggFixtures.streamWithWaveform(waveform, 48_000L);
        VoiceOggParser.Info info = VoiceOggParser.parse(ogg).orElseThrow();
        assertEquals(Base64.getEncoder().encodeToString(waveform), info.waveformBase64());
    }

    @Test
    void missingWaveformYieldsZeroWaveform() {
        byte[] ogg = VoiceOggFixtures.stream(48_000L, List.of("other=1"));
        VoiceOggParser.Info info = VoiceOggParser.parse(ogg).orElseThrow();
        byte[] decoded = Base64.getDecoder().decode(info.waveformBase64());
        assertEquals(VoiceOggParser.WAVEFORM_BYTES, decoded.length);
        assertArrayEquals(new byte[VoiceOggParser.WAVEFORM_BYTES], decoded);
    }

    @Test
    void missingOpusTagsPacketStillParses() {
        byte[] ogg = VoiceOggFixtures.stream(48_000L, null);
        assertTrue(VoiceOggParser.parse(ogg).isPresent());
    }

    @Test
    void invalidWaveformIsRejected() {
        byte[] badBase64 =
                VoiceOggFixtures.stream(
                        48_000L, List.of(VoiceOggParser.WAVEFORM_COMMENT_PREFIX + "!!!not-base64!!!"));
        assertTrue(VoiceOggParser.parse(badBase64).isEmpty());
        assertEquals("BAD_MAGIC", inspect.inspect(badBase64, "audio/ogg").code());

        // Valid base64 but decodes to 10 bytes rather than the required 64.
        byte[] wrongLength =
                VoiceOggFixtures.streamWithWaveform(new byte[10], 48_000L);
        assertTrue(VoiceOggParser.parse(wrongLength).isEmpty());
    }

    @Test
    void shortCommentSpanningPrefixBoundaryDoesNotMatchOrThrow() {
        // FUGU_ (5 bytes) + WAVE length field + FORM_v1= spells the prefix across the
        // boundary; parse() must return empty instead of throwing on a negative length.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(VoiceOggFixtures.page(VoiceOggFixtures.opusHead(), 0L, 0x02, 0));
        out.writeBytes(VoiceOggFixtures.page(VoiceOggFixtures.boundarySpanningTagsPacket(), 0L, 0, 1));
        out.writeBytes(VoiceOggFixtures.page(new byte[] {1, 2, 3}, 48_000L, 0x04, 2));
        byte[] boundary = out.toByteArray();
        assertTrue(VoiceOggParser.parse(boundary).isEmpty());
        assertEquals("BAD_MAGIC", inspect.inspect(boundary, "audio/ogg").code());

        // 16-byte comment missing only '=' followed by a 61-byte comment ('=' is the
        // next length byte): must not be treated as a waveform comment either.
        byte[] nearPrefix =
                VoiceOggFixtures.stream(48_000L, List.of("FUGU_WAVEFORM_v1", "x".repeat(61)));
        VoiceOggParser.Info info = VoiceOggParser.parse(nearPrefix).orElseThrow();
        assertEquals(VoiceOggParser.ZERO_WAVEFORM_BASE64, info.waveformBase64());
    }

    @Test
    void rejectsBadCrcTruncationAndMissingOpusHead() {
        byte[] valid = VoiceOggFixtures.stream(48_000L, List.of());
        byte[] corrupted = valid.clone();
        corrupted[corrupted.length - 1] ^= 0xFF;
        assertTrue(VoiceOggParser.parse(corrupted).isEmpty());

        byte[] truncated = new byte[valid.length - 5];
        System.arraycopy(valid, 0, truncated, 0, truncated.length);
        assertTrue(VoiceOggParser.parse(truncated).isEmpty());

        ByteArrayOutputStream noHead = new ByteArrayOutputStream();
        noHead.writeBytes(VoiceOggFixtures.page(new byte[] {'N', 'o', 'p', 'e'}, 0L, 0x02, 0));
        noHead.writeBytes(VoiceOggFixtures.page(new byte[] {1, 2, 3}, 48_000L, 0x04, 1));
        assertTrue(VoiceOggParser.parse(noHead.toByteArray()).isEmpty());
        assertEquals("BAD_MAGIC", inspect.inspect(noHead.toByteArray(), "audio/ogg").code());
    }

    @Test
    void inspectAcceptsVoiceWithAudioOrOctetStreamDeclaredType() {
        byte[] ogg = VoiceOggFixtures.stream(48_000L, List.of());
        assertTrue(inspect.inspect(ogg, "audio/ogg").ok());
        assertTrue(inspect.inspect(ogg, "application/octet-stream").ok());
        assertTrue(inspect.inspect(ogg, "audio/ogg; codecs=opus").ok());
        InspectService.Result r = inspect.inspect(ogg, "audio/ogg");
        assertEquals("audio/ogg", r.effectiveMime());
        assertEquals(1_000L, r.durationMs());
        assertEquals("MIME_MISMATCH", inspect.inspect(ogg, "image/png").code());
        assertEquals("BAD_MAGIC", inspect.inspect("OpusHead-raw".getBytes(StandardCharsets.US_ASCII), "audio/ogg").code());
    }

    @Test
    void inspectDurationLimitBoundary() {
        byte[] atLimit = VoiceOggFixtures.stream(InspectService.MAX_VOICE_DURATION_MS * 48L, List.of());
        InspectService.Result ok = inspect.inspect(atLimit, "audio/ogg");
        assertTrue(ok.ok(), ok.code());
        assertEquals(30_500L, ok.durationMs());

        byte[] overLimit = VoiceOggFixtures.stream((InspectService.MAX_VOICE_DURATION_MS + 1L) * 48L, List.of());
        InspectService.Result rejected = inspect.inspect(overLimit, "audio/ogg");
        assertFalse(rejected.ok());
        assertEquals("VOICE_TOO_LONG", rejected.code());
    }

    @Test
    void inspectVoiceOversized() {
        byte[] oversized = VoiceOggFixtures.oversizedStream();
        assertTrue(oversized.length > InspectService.MAX_VOICE_BYTES);
        InspectService.Result r = inspect.inspect(oversized, "audio/ogg");
        assertFalse(r.ok());
        assertEquals("VOICE_OVERSIZED", r.code());
    }

    @Test
    void inspectExact512KiBVoiceBoundary() {
        byte[] exact = VoiceOggFixtures.exactSizeStream(InspectService.MAX_VOICE_BYTES);
        assertEquals(InspectService.MAX_VOICE_BYTES, exact.length);
        InspectService.Result ok = inspect.inspect(exact, "audio/ogg");
        assertTrue(ok.ok(), ok.code());
        assertEquals(1_000L, ok.durationMs());

        byte[] oneOver = VoiceOggFixtures.exactSizeStream(InspectService.MAX_VOICE_BYTES + 1);
        assertEquals(InspectService.MAX_VOICE_BYTES + 1, oneOver.length);
        InspectService.Result rejected = inspect.inspect(oneOver, "audio/ogg");
        assertFalse(rejected.ok());
        assertEquals("VOICE_OVERSIZED", rejected.code());
    }

    @Test
    void imageInspectionUnchanged() {
        assertTrue(inspect.inspect(InspectService.tinyPng(), "image/png").ok());
        assertEquals("BAD_MAGIC", inspect.inspect(InspectService.fakeExe(), "application/octet-stream").code());
        assertEquals("MIME_MISMATCH", inspect.inspect(InspectService.tinyPng(), "audio/ogg").code());
    }
}

class VoiceAssetStoreTest {
    @TempDir Path tmp;

    @Test
    void voiceUsesSevenDayTtlWhileImageKeepsShortTtlAndBothPurge() throws Exception {
        long[] now = {1_000L};
        AssetStore store = new AssetStore(tmp, 10L, 604_800L, () -> now[0]);
        byte[] ogg = VoiceOggFixtures.streamWithWaveform(VoiceOggFixtures.knownWaveform(), 576_000L);
        AssetStore.AssetMeta voice = store.putVoice(ogg, "player-1", 12_000L, "dGVzdA==");
        AssetStore.AssetMeta image = store.put(InspectService.tinyPng(), "image/png", "player-1");

        assertEquals(604_800L, voice.ttlSeconds());
        assertEquals(1_000L + 604_800L, voice.expiresEpochSec());
        assertEquals(12_000L, voice.durationMs());
        assertEquals("dGVzdA==", voice.waveformBase64());
        assertTrue(voice.isVoice());
        assertTrue(Files.exists(tmp.resolve(voice.assetId() + ".ogg")));
        assertArrayEquals(ogg, store.readBytes(voice.assetId()).orElseThrow());

        assertEquals(10L, image.ttlSeconds());
        assertEquals(1_010L, image.expiresEpochSec());
        assertEquals(0L, image.durationMs());

        now[0] = 1_020L;
        assertEquals(1, store.purgeExpired());
        assertEquals(AssetStore.GoneReason.EXPIRED, store.goneReason(image.assetId()).orElseThrow());
        assertTrue(store.get(voice.assetId()).isPresent());

        now[0] = 1_000L + 604_800L;
        assertEquals(1, store.purgeExpired());
        assertEquals(AssetStore.GoneReason.EXPIRED, store.goneReason(voice.assetId()).orElseThrow());
        assertFalse(Files.exists(tmp.resolve(voice.assetId() + ".ogg")));
    }

    @Test
    void plainPutOfAudioAlsoUsesVoiceTtl() throws Exception {
        AssetStore store = new AssetStore(tmp, 10L, 604_800L);
        byte[] ogg = VoiceOggFixtures.stream(48_000L, List.of());
        AssetStore.AssetMeta meta = store.put(ogg, "audio/ogg", "player-1");
        assertEquals(604_800L, meta.ttlSeconds());
        assertTrue(Files.exists(tmp.resolve(meta.assetId() + ".ogg")));
    }

    @Test
    void reloadRestoresVoiceWithMetadataAndVoiceTtl() throws Exception {
        byte[] waveform = VoiceOggFixtures.knownWaveform();
        byte[] ogg = VoiceOggFixtures.streamWithWaveform(waveform, 288_000L);
        AssetStore first = new AssetStore(tmp, 3600L, 604_800L);
        AssetStore.AssetMeta stored = first.putVoice(ogg, "player-1", 6_000L, Base64.getEncoder().encodeToString(waveform));

        AssetStore restored = new AssetStore(tmp, 3600L, 604_800L);
        AssetStore.AssetMeta meta = restored.get(stored.assetId()).orElseThrow();
        assertEquals("audio/ogg", meta.mime());
        assertEquals(6_000L, meta.durationMs());
        assertEquals(Base64.getEncoder().encodeToString(waveform), meta.waveformBase64());
        assertEquals(604_800L, meta.ttlSeconds());
        assertEquals(604_800L, meta.expiresEpochSec() - meta.createdEpochSec());
        assertEquals("restored", meta.subject());
    }

    @Test
    void voiceCountsAgainstSubjectQuota() throws Exception {
        byte[] ogg = VoiceOggFixtures.stream(48_000L, List.of());
        AssetStore store =
                new AssetStore(
                        tmp, 3600L, 604_800L, () -> System.currentTimeMillis() / 1000L, Long.MAX_VALUE, ogg.length);
        store.putVoice(ogg, "player-1", 1_000L, null);
        assertThrows(
                AssetStore.QuotaExceededException.class,
                () -> store.putVoice(ogg, "player-1", 1_000L, null));
        assertEquals(ogg.length, store.liveBytesForSubject("player-1"));
    }

    @Test
    void defaultVoiceTtlIsSevenDays() throws Exception {
        AssetStore store = new AssetStore(tmp, 3600L);
        assertEquals(604_800L, store.voiceAssetTtlSeconds());
        assertEquals(AssetStore.DEFAULT_VOICE_ASSET_TTL_SECONDS, store.voiceAssetTtlSeconds());
    }

    @Test
    void reloadSkipsInvalidOversizedAndTooLongVoiceFiles() throws Exception {
        String invalidId = UUID.randomUUID().toString();
        String oversizedId = UUID.randomUUID().toString();
        String tooLongId = UUID.randomUUID().toString();
        String validId = UUID.randomUUID().toString();
        Files.write(tmp.resolve(invalidId + ".ogg"), "not an ogg stream".getBytes(StandardCharsets.US_ASCII));
        Files.write(tmp.resolve(oversizedId + ".ogg"), new byte[InspectService.MAX_VOICE_BYTES + 1]);
        Files.write(
                tmp.resolve(tooLongId + ".ogg"),
                VoiceOggFixtures.stream(31_000L * 48L, List.of()));
        Files.write(tmp.resolve(validId + ".ogg"), VoiceOggFixtures.stream(48_000L, List.of()));

        AssetStore restored = new AssetStore(tmp, 3600L, 604_800L);
        assertTrue(restored.get(invalidId).isEmpty());
        assertTrue(restored.get(oversizedId).isEmpty());
        assertTrue(restored.get(tooLongId).isEmpty());
        AssetStore.AssetMeta valid = restored.get(validId).orElseThrow();
        assertEquals("audio/ogg", valid.mime());
        assertEquals(1_000L, valid.durationMs());
        assertEquals(1, restored.liveCount());
    }

    @Test
    void voiceTtlAboveCapFallsBackAndSaturatingAddNeverOverflows() throws Exception {
        AssetStore overCap = new AssetStore(tmp.resolve("over-cap"), 3600L, Long.MAX_VALUE);
        assertEquals(AssetStore.DEFAULT_VOICE_ASSET_TTL_SECONDS, overCap.voiceAssetTtlSeconds());
        AssetStore atCap =
                new AssetStore(tmp.resolve("at-cap"), 3600L, AssetStore.MAX_VOICE_ASSET_TTL_SECONDS);
        assertEquals(31_622_400L, atCap.voiceAssetTtlSeconds());
        assertEquals(12L, AssetStore.saturatingAdd(5L, 7L));
        assertEquals(Long.MAX_VALUE, AssetStore.saturatingAdd(Long.MAX_VALUE, 1L));
        assertEquals(Long.MAX_VALUE, AssetStore.saturatingAdd(Long.MAX_VALUE - 10L, 100L));
    }
}

class VoiceGatewayActionsTest {
    @TempDir Path tmp;

    private static String json(GatewayActions.Reply reply) {
        return new String(reply.body(), StandardCharsets.UTF_8);
    }

    @Test
    void importVoiceThenReadTokenAndRawBytes() throws Exception {
        TokenService tokens = new TokenService("secret", "dep-test", 60);
        AssetStore store = new AssetStore(tmp, 3600L, 604_800L);
        byte[] ogg = VoiceOggFixtures.streamWithWaveform(VoiceOggFixtures.knownWaveform(), 600_000L);
        DiscordCdnFetcher.Transport transport =
                uri -> new DiscordCdnFetcher.Exchange(200, null, ogg, "audio/ogg");
        GatewayActions.Reply imported =
                GatewayActions.importUrl(
                        tokens,
                        store,
                        new InspectService(InspectService.DEFAULT_MAX_BYTES),
                        "https://cdn.discordapp.com/attachments/1/2/voice.ogg",
                        "player-1",
                        transport,
                        InspectService.DEFAULT_MAX_BYTES);
        assertEquals(200, imported.status(), json(imported));
        String body = json(imported);
        assertTrue(body.contains("\"mime\":\"audio/ogg\""));
        assertTrue(body.contains("\"durationMs\":12500"), body);
        String assetId = TokenService.extractString(body, "assetId");

        AssetStore.AssetMeta meta = store.get(assetId).orElseThrow();
        assertEquals(604_800L, meta.ttlSeconds());
        assertEquals(12_500L, meta.durationMs());

        // The read token issued at import time serves the raw Ogg once.
        String importToken = TokenService.extractString(body, "readToken");
        GatewayActions.Reply raw =
                GatewayActions.previewBytes(tokens, store, "dep-test", assetId, "Bearer " + importToken);
        assertEquals(200, raw.status());
        assertEquals("audio/ogg", raw.contentType());
        assertArrayEquals(ogg, raw.body());
        assertEquals(
                401,
                GatewayActions.previewBytes(tokens, store, "dep-test", assetId, "Bearer " + importToken).status());

        GatewayActions.Reply minted = GatewayActions.readToken(tokens, store, assetId, "viewer-1");
        assertEquals(200, minted.status());
        assertTrue(json(minted).contains("\"durationMs\":12500"), json(minted));
        String token = TokenService.extractString(json(minted), "readToken");
        GatewayActions.Reply viaRawBytes = GatewayActions.rawBytes(tokens, store, "dep-test", assetId, "Bearer " + token);
        assertEquals(200, viaRawBytes.status());
        assertEquals("audio/ogg", viaRawBytes.contentType());
        assertArrayEquals(ogg, viaRawBytes.body());
    }

    @Test
    void importRejectsTooLongAndOversizedVoice() throws Exception {
        TokenService tokens = new TokenService("secret", "dep-test", 60);
        AssetStore store = new AssetStore(tmp, 3600L, 604_800L);
        InspectService inspect = new InspectService(InspectService.DEFAULT_MAX_BYTES);

        byte[] tooLong = VoiceOggFixtures.stream(31_000L * 48L, List.of());
        GatewayActions.Reply longReply =
                GatewayActions.importUrl(
                        tokens,
                        store,
                        inspect,
                        "https://cdn.discordapp.com/attachments/1/2/long.ogg",
                        "player-1",
                        uri -> new DiscordCdnFetcher.Exchange(200, null, tooLong, "audio/ogg"),
                        InspectService.DEFAULT_MAX_BYTES);
        assertEquals(400, longReply.status());
        assertTrue(json(longReply).contains("VOICE_TOO_LONG"), json(longReply));

        byte[] oversized = VoiceOggFixtures.oversizedStream();
        GatewayActions.Reply bigReply =
                GatewayActions.importUrl(
                        tokens,
                        store,
                        inspect,
                        "https://cdn.discordapp.com/attachments/1/2/big.ogg",
                        "player-1",
                        uri -> new DiscordCdnFetcher.Exchange(200, null, oversized, "audio/ogg"),
                        InspectService.DEFAULT_MAX_BYTES);
        assertEquals(413, bigReply.status(), json(bigReply));
        assertTrue(json(bigReply).contains("VOICE_OVERSIZED"), json(bigReply));
    }

    @Test
    void expiredVoiceIs410AndUnknownIs404() throws Exception {
        long[] now = {1_000L};
        TokenService tokens = new TokenService("secret", "dep-test", 60_000);
        AssetStore store = new AssetStore(tmp, 3600L, 100L, () -> now[0]);
        byte[] ogg = VoiceOggFixtures.stream(48_000L, List.of());
        AssetStore.AssetMeta meta = store.putVoice(ogg, "player-1", 1_000L, null);

        GatewayActions.Reply minted = GatewayActions.readToken(tokens, store, meta.assetId(), "viewer-1");
        assertEquals(200, minted.status());
        String token = TokenService.extractString(json(minted), "readToken");

        now[0] = 1_200L;
        GatewayActions.Reply fresh = GatewayActions.readToken(tokens, store, meta.assetId(), "viewer-1");
        assertEquals(410, fresh.status());
        assertTrue(json(fresh).contains("ASSET_EXPIRED"), json(fresh));

        GatewayActions.Reply bytes =
                GatewayActions.previewBytes(tokens, store, "dep-test", meta.assetId(), "Bearer " + token);
        assertEquals(410, bytes.status());
        assertTrue(json(bytes).contains("ASSET_EXPIRED"), json(bytes));

        GatewayActions.Reply unknown =
                GatewayActions.readToken(tokens, store, UUID.randomUUID().toString(), "viewer-1");
        assertEquals(404, unknown.status());
        assertTrue(json(unknown).contains("UNKNOWN_ASSET"), json(unknown));
    }
}

/** Local mock Discord webhook: captures multipart bodies and answers scripted statuses. */
final class MockDiscordWebhook implements AutoCloseable {
    static final String SUCCESS_JSON =
            "{\"id\":\"1\",\"url\":\"https://discord.com/channels/1/2/3\","
                    + "\"attachments\":[{\"url\":\"https://cdn.discordapp.com/attachments/1/2/voice-message.ogg\"}]}";

    private final HttpServer server;
    final List<byte[]> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger counter = new AtomicInteger();
    private final int[] statuses;

    MockDiscordWebhook(int... statuses) throws Exception {
        this.statuses = statuses;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        server.createContext(
                "/webhook",
                ex -> {
                    byte[] body = ex.getRequestBody().readAllBytes();
                    requests.add(body);
                    int index = counter.getAndIncrement();
                    int status = index < statuses.length ? statuses[index] : 200;
                    byte[] response =
                            (status >= 200 && status < 300)
                                    ? SUCCESS_JSON.getBytes(StandardCharsets.UTF_8)
                                    : "{\"message\":\"bad form\"}".getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(status, response.length);
                    ex.getResponseBody().write(response);
                    ex.close();
                });
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/webhook";
    }

    String requestText(int index) {
        return new String(requests.get(index), StandardCharsets.ISO_8859_1);
    }

    @Override
    public void close() {
        server.stop(0);
    }
}

class VoiceDiscordPosterTest {
    @Test
    void voiceMultipartContainsFlagsDurationWaveformAndFile() throws Exception {
        byte[] ogg = VoiceOggFixtures.stream(576_000L, List.of());
        String waveform = Base64.getEncoder().encodeToString(VoiceOggFixtures.knownWaveform());
        byte[] multipart =
                DiscordWebhookPoster.buildVoiceMultipart("bound", ogg, "MC:alice", 12_500L, waveform);
        String text = new String(multipart, StandardCharsets.ISO_8859_1);
        assertTrue(text.contains("payload_json"), text);
        assertTrue(text.contains("\"flags\":8192"), text);
        assertTrue(text.contains("\"duration_sec\":12.5"), text);
        assertTrue(text.contains("\"waveform\":\"" + waveform + "\""), text);
        assertTrue(text.contains("MC:alice"), text);
        assertTrue(text.contains("filename=\"voice-message.ogg\""), text);
        assertTrue(text.contains("audio/ogg"), text);
        assertTrue(text.contains("files[0]"), text);
    }

    @Test
    void durationSecFormatting() {
        assertEquals("0.0", DiscordWebhookPoster.formatDurationSec(0L));
        assertEquals("12.0", DiscordWebhookPoster.formatDurationSec(12_000L));
        assertEquals("12.5", DiscordWebhookPoster.formatDurationSec(12_500L));
        assertEquals("12.04", DiscordWebhookPoster.formatDurationSec(12_040L));
        assertEquals("12.001", DiscordWebhookPoster.formatDurationSec(12_001L));
    }

    @Test
    void postVoiceSuccessIsReportedAsVoiceMessage() throws Exception {
        try (MockDiscordWebhook mock = new MockDiscordWebhook(200)) {
            DiscordWebhookPoster poster = new DiscordWebhookPoster(mock.url());
            byte[] ogg = VoiceOggFixtures.stream(576_000L, List.of());
            DiscordWebhookPoster.Result result = poster.postVoice(ogg, "MC:alice", 12_000L, null);
            assertTrue(result.ok(), result.code());
            assertTrue(result.voiceMessage());
            assertEquals("https://discord.com/channels/1/2/3", result.messageUrl());
            assertEquals(
                    "https://cdn.discordapp.com/attachments/1/2/voice-message.ogg", result.attachmentUrl());
            assertEquals("1", result.messageId());
            assertEquals(1, mock.requests.size());
            assertTrue(mock.requestText(0).contains("\"flags\":8192"));
        }
    }

    @Test
    void postVoiceFallsBackToPlainAttachmentOnHttpRejection() throws Exception {
        try (MockDiscordWebhook mock = new MockDiscordWebhook(400, 200)) {
            DiscordWebhookPoster poster = new DiscordWebhookPoster(mock.url());
            byte[] ogg = VoiceOggFixtures.stream(576_000L, List.of());
            DiscordWebhookPoster.Result result = poster.postVoice(ogg, "MC:bob", 12_000L, null);
            assertTrue(result.ok(), result.code());
            assertFalse(result.voiceMessage());
            assertEquals("1", result.messageId());
            assertEquals(2, mock.requests.size());
            assertTrue(mock.requestText(0).contains("\"flags\":8192"));
            String fallback = mock.requestText(1);
            assertFalse(fallback.contains("\"flags\""), fallback);
            assertTrue(fallback.contains("MC:bob"), fallback);
            assertTrue(fallback.contains("filename=\"voice-message.ogg\""), fallback);
        }
    }

    @Test
    void postVoiceFallbackFailureSurfacesFallbackCode() throws Exception {
        try (MockDiscordWebhook mock = new MockDiscordWebhook(400, 500)) {
            DiscordWebhookPoster poster = new DiscordWebhookPoster(mock.url());
            byte[] ogg = VoiceOggFixtures.stream(576_000L, List.of());
            DiscordWebhookPoster.Result result = poster.postVoice(ogg, "MC:carol", 12_000L, null);
            assertFalse(result.ok());
            assertEquals("DISCORD_HTTP_500", result.code());
            assertFalse(result.voiceMessage());
            assertEquals(2, mock.requests.size());
        }
    }

    @Test
    void postVoiceDisabledWebhook() throws Exception {
        DiscordWebhookPoster poster = new DiscordWebhookPoster("");
        DiscordWebhookPoster.Result result =
                poster.postVoice(VoiceOggFixtures.stream(48_000L, List.of()), "MC:dave", 1_000L, null);
        assertFalse(result.ok());
        assertEquals("DISCORD_DISABLED", result.code());
        assertFalse(result.voiceMessage());
    }
}

class VoiceHttpIntegrationTest {
    private static final String SECRET = "test-control-secret-0123456789abcdef";
    private static final String DEPLOYMENT = "deploy-voice-test";

    @Test
    void uploadInspectMetaReadTokenBytesAndDiscordPost(@TempDir Path dir) throws Exception {
        try (MockDiscordWebhook mock = new MockDiscordWebhook(200, 400, 200)) {
            MediaGatewayMain.ServerConfig cfg =
                    MediaGatewayMain.ServerConfig.defaults(
                                    0, SECRET, DEPLOYMENT, dir.resolve("assets"), dir.resolve("packs"), null)
                            .withWebhookUrl(mock.url())
                            .withVoiceAssetTtlSeconds(604_800L);
            assertEquals(604_800L, cfg.voiceAssetTtlSeconds());
            try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(cfg)) {
                HttpClient http = HttpClient.newHttpClient();
                String base = server.baseUrl();

                HttpResponse<String> health =
                        http.send(
                                HttpRequest.newBuilder(URI.create(base + "/health")).GET().build(),
                                HttpResponse.BodyHandlers.ofString());
                assertEquals(200, health.statusCode());
                assertTrue(health.body().contains("\"assetTtlSec\":3600"), health.body());
                assertTrue(health.body().contains("\"voiceAssetTtlSec\":604800"), health.body());

                byte[] waveform = VoiceOggFixtures.knownWaveform();
                byte[] ogg = VoiceOggFixtures.streamWithWaveform(waveform, 576_000L);

                // /v1/inspect accepts voice.
                HttpResponse<String> inspected =
                        http.send(
                                HttpRequest.newBuilder(URI.create(base + "/v1/inspect"))
                                        .header("X-Fugu-Media-Secret", SECRET)
                                        .header("Content-Type", "audio/ogg")
                                        .POST(HttpRequest.BodyPublishers.ofByteArray(ogg))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                assertEquals(200, inspected.statusCode(), inspected.body());
                assertTrue(inspected.body().contains("\"code\":\"OK\""), inspected.body());
                assertTrue(inspected.body().contains("\"durationMs\":12000"), inspected.body());

                // Upload a valid voice asset; every later step reuses this assetId.
                String uploader = UUID.randomUUID().toString();
                String uploadToken = uploadToken(http, base, uploader);
                long beforeUpload = System.currentTimeMillis() / 1000L;
                HttpResponse<String> uploaded = upload(http, base, uploadToken, ogg, "audio/ogg");
                assertEquals(200, uploaded.statusCode(), uploaded.body());
                assertTrue(uploaded.body().contains("\"mime\":\"audio/ogg\""), uploaded.body());
                assertTrue(uploaded.body().contains("\"durationMs\":12000"), uploaded.body());
                String assetId = TokenService.extractString(uploaded.body(), "assetId");
                long expires = Long.parseLong(extractLong(uploaded.body(), "expires"));
                assertTrue(
                        expires >= beforeUpload + 604_800L - 5L && expires <= beforeUpload + 604_800L + 5L,
                        "expires=" + expires + " before=" + beforeUpload);

                // Too-long and oversized uploads are rejected with the voice codes.
                byte[] tooLong = VoiceOggFixtures.stream(31_000L * 48L, List.of());
                HttpResponse<String> longUpload =
                        upload(http, base, uploadToken(http, base, UUID.randomUUID().toString()), tooLong, "audio/ogg");
                assertEquals(400, longUpload.statusCode(), longUpload.body());
                assertTrue(longUpload.body().contains("VOICE_TOO_LONG"), longUpload.body());

                HttpResponse<String> bigUpload =
                        upload(
                                http,
                                base,
                                uploadToken(http, base, UUID.randomUUID().toString()),
                                VoiceOggFixtures.oversizedStream(),
                                "audio/ogg");
                assertEquals(413, bigUpload.statusCode(), bigUpload.body());
                assertTrue(bigUpload.body().contains("VOICE_OVERSIZED"), bigUpload.body());

                // Meta: durationMs always for voice; sub/expires only for the trusted secret.
                HttpResponse<String> metaPublic =
                        http.send(
                                HttpRequest.newBuilder(URI.create(base + "/v1/assets/" + assetId + "/meta"))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                assertEquals(200, metaPublic.statusCode(), metaPublic.body());
                assertTrue(metaPublic.body().contains("\"durationMs\":12000"), metaPublic.body());
                assertFalse(metaPublic.body().contains("\"sub\":"), metaPublic.body());

                HttpResponse<String> metaTrusted =
                        http.send(
                                HttpRequest.newBuilder(URI.create(base + "/v1/assets/" + assetId + "/meta"))
                                        .header("X-Fugu-Media-Secret", SECRET)
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                assertEquals(200, metaTrusted.statusCode(), metaTrusted.body());
                assertTrue(metaTrusted.body().contains("\"sub\":\"" + uploader + "\""), metaTrusted.body());
                assertTrue(metaTrusted.body().contains("\"expires\":"), metaTrusted.body());

                // Read token carries durationMs; bytes serves the original Ogg exactly once.
                String readToken = mintReadToken(http, base, assetId, "viewer-1");
                HttpResponse<byte[]> bytes =
                        http.send(
                                HttpRequest.newBuilder(URI.create(base + "/v1/assets/" + assetId + "/bytes"))
                                        .header("Authorization", "Bearer " + readToken)
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, bytes.statusCode());
                assertEquals("audio/ogg", bytes.headers().firstValue("Content-Type").orElse(""));
                assertArrayEquals(ogg, bytes.body());

                // Discord: voice-message form succeeds first (mock request 1).
                HttpResponse<String> posted = discordPost(http, base, assetId, "MC:alice");
                assertEquals(200, posted.statusCode(), posted.body());
                assertTrue(posted.body().contains("\"voiceMessage\":true"), posted.body());
                assertTrue(posted.body().contains("\"messageUrl\":"), posted.body());
                assertTrue(posted.body().contains("\"attachmentUrl\":"), posted.body());
                assertTrue(posted.body().contains("\"messageId\":\"1\""), posted.body());
                assertEquals(1, mock.requests.size());
                String voiceRequest = mock.requestText(0);
                assertTrue(voiceRequest.contains("\"flags\":8192"), voiceRequest);
                assertTrue(voiceRequest.contains("\"duration_sec\":12.0"), voiceRequest);
                assertTrue(
                        voiceRequest.contains(
                                "\"waveform\":\"" + Base64.getEncoder().encodeToString(waveform) + "\""),
                        voiceRequest);
                assertTrue(voiceRequest.contains("MC:alice"), voiceRequest);

                // Second asset: mock rejects the voice form (400) then accepts the fallback.
                HttpResponse<String> uploaded2 =
                        upload(http, base, uploadToken(http, base, UUID.randomUUID().toString()), ogg, "audio/ogg");
                assertEquals(200, uploaded2.statusCode(), uploaded2.body());
                String assetId2 = TokenService.extractString(uploaded2.body(), "assetId");
                HttpResponse<String> posted2 = discordPost(http, base, assetId2, "MC:bob");
                assertEquals(200, posted2.statusCode(), posted2.body());
                assertTrue(posted2.body().contains("\"voiceMessage\":false"), posted2.body());
                assertTrue(posted2.body().contains("\"messageId\":\"1\""), posted2.body());
                assertEquals(3, mock.requests.size());
                assertFalse(mock.requestText(2).contains("\"flags\""), mock.requestText(2));

                // Unknown asset read-token stays 404.
                HttpResponse<String> unknown =
                        http.send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        base
                                                                + "/v1/assets/"
                                                                + UUID.randomUUID()
                                                                + "/read-token"))
                                        .header("X-Fugu-Media-Secret", SECRET)
                                        .header("Content-Type", "application/json")
                                        .POST(HttpRequest.BodyPublishers.ofString("{\"sub\":\"viewer-1\"}"))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                assertEquals(404, unknown.statusCode(), unknown.body());
                assertTrue(unknown.body().contains("UNKNOWN_ASSET"), unknown.body());
            }
        }
    }

    @Test
    void voiceTtlCliParsingFallsBackToDefault() {
        assertEquals(604_800L, MediaGatewayMain.parseVoiceAssetTtlSeconds("604800"));
        assertEquals(123L, MediaGatewayMain.parseVoiceAssetTtlSeconds("123"));
        assertEquals(604_800L, MediaGatewayMain.parseVoiceAssetTtlSeconds(null));
        assertEquals(604_800L, MediaGatewayMain.parseVoiceAssetTtlSeconds("abc"));
        assertEquals(604_800L, MediaGatewayMain.parseVoiceAssetTtlSeconds("0"));
        assertEquals(604_800L, MediaGatewayMain.parseVoiceAssetTtlSeconds("-9"));
    }

    @Test
    void voiceTtlAbove366DayCapFallsBackToDefault(@TempDir Path dir) {
        assertEquals(31_622_400L, MediaGatewayMain.parseVoiceAssetTtlSeconds("31622400"));
        assertEquals(604_800L, MediaGatewayMain.parseVoiceAssetTtlSeconds("31622401"));
        assertEquals(604_800L, MediaGatewayMain.parseVoiceAssetTtlSeconds(String.valueOf(Long.MAX_VALUE)));
        assertNull(MediaGatewayMain.tryParseVoiceAssetTtlSeconds("31622401"));
        assertEquals(
                31_622_400L,
                MediaGatewayMain.tryParseVoiceAssetTtlSeconds("31622400").longValue());
        MediaGatewayMain.ServerConfig cfg =
                MediaGatewayMain.ServerConfig.defaults(
                                0, SECRET, DEPLOYMENT, dir.resolve("assets"), dir.resolve("packs"), null)
                        .withVoiceAssetTtlSeconds(Long.MAX_VALUE);
        assertEquals(AssetStore.DEFAULT_VOICE_ASSET_TTL_SECONDS, cfg.voiceAssetTtlSeconds());
    }

    @Test
    void inspectOversizedStays400WhileUploadStays413(@TempDir Path dir) throws Exception {
        MediaGatewayMain.ServerConfig cfg =
                MediaGatewayMain.ServerConfig.defaults(
                        0, SECRET, DEPLOYMENT, dir.resolve("assets"), dir.resolve("packs"), null);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(cfg)) {
            HttpClient http = HttpClient.newHttpClient();
            String base = server.baseUrl();

            // Oversized image on /v1/inspect: legacy contract is 400 (not 413).
            byte[] hugePng = new byte[InspectService.DEFAULT_MAX_BYTES + 100];
            System.arraycopy(InspectService.tinyPng(), 0, hugePng, 0, InspectService.tinyPng().length);
            HttpResponse<String> inspectedPng =
                    http.send(
                            HttpRequest.newBuilder(URI.create(base + "/v1/inspect"))
                                    .header("X-Fugu-Media-Secret", SECRET)
                                    .header("Content-Type", "image/png")
                                    .POST(HttpRequest.BodyPublishers.ofByteArray(hugePng))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(400, inspectedPng.statusCode(), inspectedPng.body());
            assertTrue(inspectedPng.body().contains("\"code\":\"OVERSIZED\""), inspectedPng.body());

            // Oversized voice on /v1/inspect: also 400, while /v1/upload keeps 413.
            HttpResponse<String> inspectedVoice =
                    http.send(
                            HttpRequest.newBuilder(URI.create(base + "/v1/inspect"))
                                    .header("X-Fugu-Media-Secret", SECRET)
                                    .header("Content-Type", "audio/ogg")
                                    .POST(HttpRequest.BodyPublishers.ofByteArray(VoiceOggFixtures.oversizedStream()))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(400, inspectedVoice.statusCode(), inspectedVoice.body());
            assertTrue(inspectedVoice.body().contains("VOICE_OVERSIZED"), inspectedVoice.body());

            HttpResponse<String> uploadedVoice =
                    upload(
                            http,
                            base,
                            uploadToken(http, base, UUID.randomUUID().toString()),
                            VoiceOggFixtures.oversizedStream(),
                            "audio/ogg");
            assertEquals(413, uploadedVoice.statusCode(), uploadedVoice.body());
            assertTrue(uploadedVoice.body().contains("VOICE_OVERSIZED"), uploadedVoice.body());
        }
    }

    private static String extractLong(String json, String field) {
        String needle = "\"" + field + "\":";
        int start = json.indexOf(needle) + needle.length();
        int end = start;
        while (end < json.length() && (Character.isDigit(json.charAt(end)) || json.charAt(end) == '-')) {
            end++;
        }
        return json.substring(start, end);
    }

    private static String uploadToken(HttpClient http, String base, String sub) throws Exception {
        HttpResponse<String> rsp =
                http.send(
                        HttpRequest.newBuilder(URI.create(base + "/v1/token"))
                                .header("X-Fugu-Media-Secret", SECRET)
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString("{\"sub\":\"" + sub + "\"}"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertEquals(200, rsp.statusCode(), rsp.body());
        return TokenService.extractString(rsp.body(), "token");
    }

    private static HttpResponse<String> upload(
            HttpClient http, String base, String token, byte[] body, String contentType) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(base + "/v1/upload"))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", contentType)
                        .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String mintReadToken(HttpClient http, String base, String assetId, String sub) throws Exception {
        HttpResponse<String> rsp =
                http.send(
                        HttpRequest.newBuilder(URI.create(base + "/v1/assets/" + assetId + "/read-token"))
                                .header("X-Fugu-Media-Secret", SECRET)
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString("{\"sub\":\"" + sub + "\"}"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertEquals(200, rsp.statusCode(), rsp.body());
        assertTrue(rsp.body().contains("\"durationMs\":12000"), rsp.body());
        return TokenService.extractString(rsp.body(), "readToken");
    }

    private static HttpResponse<String> discordPost(HttpClient http, String base, String assetId, String caption)
            throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create(base + "/v1/discord/post"))
                        .header("X-Fugu-Media-Secret", SECRET)
                        .header("Content-Type", "application/json")
                        .POST(
                                HttpRequest.BodyPublishers.ofString(
                                        "{\"assetId\":\"" + assetId + "\",\"caption\":\"" + caption + "\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
