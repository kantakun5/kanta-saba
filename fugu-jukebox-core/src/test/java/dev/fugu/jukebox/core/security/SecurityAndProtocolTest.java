package dev.fugu.jukebox.core.security;

import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.ListeningEntry;
import dev.fugu.jukebox.core.model.PlayerJukeboxSettings;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import dev.fugu.jukebox.core.protocol.StrictJson;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SecurityAndProtocolTest {
    private static final String SECRET = "super-secret-master-key-for-test-only";
    private static final String SUB_A = "11111111-2222-3333-4444-555555555555";
    private static final String SUB_B = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
    private static final String HASH_A = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String HASH_B = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210";
    private static final String DEP = "prod-tokyo-1";

    @Test
    void jukeboxTokenKeySeparationAndClaimVerification() throws Exception {
        long now = 1_800_000_000L;
        long exp = now + 900L;
        String token = JukeboxToken.mint(SECRET, SUB_A, DEP, HASH_A, JukeboxToken.KIND_AUDIO, exp);

        JukeboxToken.VerificationResult ok = JukeboxToken.verifyForSubject(
                SECRET, token, SUB_A, DEP, HASH_A, JukeboxToken.KIND_AUDIO, now
        );
        assertTrue(ok.valid(), ok.error());
        assertEquals(SUB_A, ok.claims().sub());
        assertEquals(JukeboxToken.AUDIENCE, ok.claims().aud());
        assertEquals(HASH_A, ok.claims().hash());

        // Cross-sub, cross-hash, cross-kind, cross-dep, expired -> ALL rejected
        assertFalse(JukeboxToken.verifyForSubject(SECRET, token, SUB_B, DEP, HASH_A, JukeboxToken.KIND_AUDIO, now).valid());
        assertFalse(JukeboxToken.verifyForSubject(SECRET, token, SUB_A, DEP, HASH_B, JukeboxToken.KIND_AUDIO, now).valid());
        assertFalse(JukeboxToken.verifyForSubject(SECRET, token, SUB_A, DEP, HASH_A, JukeboxToken.KIND_COVER, now).valid());
        assertFalse(JukeboxToken.verifyForSubject(SECRET, token, SUB_A, "other-dep", HASH_A, JukeboxToken.KIND_AUDIO, now).valid());
        assertFalse(JukeboxToken.verifyForSubject(SECRET, token, SUB_A, DEP, HASH_A, JukeboxToken.KIND_AUDIO, exp + 1).valid());
        assertFalse(JukeboxToken.verifyForSubject("wrong-secret", token, SUB_A, DEP, HASH_A, JukeboxToken.KIND_AUDIO, now).valid());

        // Key separation check: signing directly with raw masterSecret (without HKDF/HMAC label) MUST fail!
        String payloadB64 = token.substring(0, token.indexOf('.'));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String rawSignedToken = payloadB64 + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(
                        mac.doFinal(payloadB64.getBytes(StandardCharsets.UTF_8))
                );
        assertFalse(JukeboxToken.verify(SECRET, rawSignedToken, DEP, HASH_A, JukeboxToken.KIND_AUDIO, now).valid());
    }

    @Test
    void rangeParserCoversAllEdgeCasesAnd2MiBClamp() {
        long tenMiB = 10L * 1024L * 1024L;

        // No range
        RangeParser.ParseResult none = RangeParser.parse((String) null, tenMiB);
        assertEquals(RangeParser.Status.NO_RANGE, none.status());

        // Closed range
        RangeParser.ParseResult closed = RangeParser.parse("bytes=100-199", 1000L);
        assertEquals(RangeParser.Status.VALID, closed.status());
        assertEquals(100L, closed.start());
        assertEquals(199L, closed.end());
        assertEquals(100L, closed.contentLength());
        assertEquals("bytes 100-199/1000", closed.contentRangeHeader());

        // Open-ended range clamped to 2 MiB maxChunkBytes
        RangeParser.ParseResult clamped = RangeParser.parse("bytes=0-", tenMiB);
        assertEquals(RangeParser.Status.VALID, clamped.status());
        assertEquals(0L, clamped.start());
        assertEquals(RangeParser.DEFAULT_MAX_CHUNK_BYTES - 1L, clamped.end());
        assertEquals(RangeParser.DEFAULT_MAX_CHUNK_BYTES, clamped.contentLength());
        assertEquals("bytes 0-" + (RangeParser.DEFAULT_MAX_CHUNK_BYTES - 1L) + "/" + tenMiB, clamped.contentRangeHeader());

        // Suffix range
        RangeParser.ParseResult suffix = RangeParser.parse("bytes=-250", 1000L);
        assertEquals(RangeParser.Status.VALID, suffix.status());
        assertEquals(750L, suffix.start());
        assertEquals(999L, suffix.end());
        assertEquals(250L, suffix.contentLength());

        // Edge cases -> UNSATISFIABLE (416)
        RangeParser.ParseResult suffixZero = RangeParser.parse("bytes=-0", 1000L);
        assertEquals(RangeParser.Status.UNSATISFIABLE, suffixZero.status());
        assertEquals("bytes */1000", suffixZero.contentRangeHeader());

        RangeParser.ParseResult startAtEof = RangeParser.parse("bytes=1000-", 1000L);
        assertEquals(RangeParser.Status.UNSATISFIABLE, startAtEof.status());
        assertEquals("bytes */1000", startAtEof.contentRangeHeader());

        RangeParser.ParseResult emptyFile = RangeParser.parse("bytes=0-0", 0L);
        assertEquals(RangeParser.Status.UNSATISFIABLE, emptyFile.status());
        assertEquals("bytes */0", emptyFile.contentRangeHeader());

        // Edge cases -> INVALID
        assertEquals(RangeParser.Status.INVALID, RangeParser.parse("bytes=9999999999999999999999-", 1000L).status());
        assertEquals(RangeParser.Status.INVALID, RangeParser.parse("bytes=-1-10", 1000L).status());
        assertEquals(RangeParser.Status.INVALID, RangeParser.parse("bytes=--5", 1000L).status());
        assertEquals(RangeParser.Status.INVALID, RangeParser.parse("bytes=50-10", 1000L).status());
        assertEquals(RangeParser.Status.INVALID, RangeParser.parse("bytes=0-10, 20-30", 1000L).status());
        assertEquals(RangeParser.Status.INVALID, RangeParser.parse(List.of("bytes=0-10", "bytes=20-30"), 1000L).status());
        assertEquals(RangeParser.Status.INVALID, RangeParser.parse("items=0-10", 1000L).status());
    }

    @Test
    void rangeParserSuffixLargerThanMaxChunkAlwaysReturnsActualFileTail() {
        long tenMiB = 10L * 1024L * 1024L;
        long twoMiB = RangeParser.DEFAULT_MAX_CHUNK_BYTES;

        // JB-35: suffix > maxChunkBytes (and < fileSize) must return [fileSize - maxChunkBytes, fileSize - 1]
        RangeParser.ParseResult tail5MiB = RangeParser.parse("bytes=-5242880", tenMiB);
        assertEquals(RangeParser.Status.VALID, tail5MiB.status());
        assertEquals(tenMiB - twoMiB, tail5MiB.start());
        assertEquals(tenMiB - 1L, tail5MiB.end());
        assertEquals(twoMiB, tail5MiB.contentLength());
        assertEquals("bytes " + (tenMiB - twoMiB) + "-" + (tenMiB - 1L) + "/" + tenMiB, tail5MiB.contentRangeHeader());

        // suffix > fileSize > maxChunkBytes must still return actual tail [fileSize - maxChunkBytes, fileSize - 1]
        RangeParser.ParseResult tailHuge = RangeParser.parse("bytes=-20971520", tenMiB);
        assertEquals(RangeParser.Status.VALID, tailHuge.status());
        assertEquals(tenMiB - twoMiB, tailHuge.start());
        assertEquals(tenMiB - 1L, tailHuge.end());
        assertEquals(twoMiB, tailHuge.contentLength());

        // Custom smaller maxChunkBytes cap
        RangeParser.ParseResult customTail = RangeParser.parse("bytes=-250", 1000L, 100L);
        assertEquals(RangeParser.Status.VALID, customTail.status());
        assertEquals(900L, customTail.start());
        assertEquals(999L, customTail.end());
        assertEquals(100L, customTail.contentLength());
        assertEquals("bytes 900-999/1000", customTail.contentRangeHeader());

        // File smaller than maxChunkBytes with huge suffix -> entire file [0, fileSize - 1]
        RangeParser.ParseResult smallFile = RangeParser.parse("bytes=-4096", 512L, 2048L);
        assertEquals(RangeParser.Status.VALID, smallFile.status());
        assertEquals(0L, smallFile.start());
        assertEquals(511L, smallFile.end());
        assertEquals(512L, smallFile.contentLength());

        // Overflow-safe check at Long.MAX_VALUE
        RangeParser.ParseResult maxLongTail = RangeParser.parse("bytes=-" + Long.MAX_VALUE, Long.MAX_VALUE, twoMiB);
        assertEquals(RangeParser.Status.VALID, maxLongTail.status());
        assertEquals(Long.MAX_VALUE - twoMiB, maxLongTail.start());
        assertEquals(Long.MAX_VALUE - 1L, maxLongTail.end());
        assertEquals(twoMiB, maxLongTail.contentLength());
    }

    @Test
    void urlSafetyBlocksSsrfVariantsAndValidatesAllResolvedIps() throws Exception {
        InetAddress publicIp = InetAddress.getByAddress(new byte[]{(byte) 93, (byte) 184, (byte) 216, 34});
        InetAddress privateIp = InetAddress.getByAddress(new byte[]{10, 0, 0, 5});
        UrlSafety.DnsResolver mockPublic = host -> new InetAddress[]{publicIp};
        UrlSafety.DnsResolver mockMixed = host -> new InetAddress[]{publicIp, privateIp};

        // Public URL with allowlist passes
        UrlSafety.ValidationResult ok = UrlSafety.validateUrl(
                "https://music.youtube.com/watch?v=abc", Set.of("youtube.com"), mockPublic
        );
        assertTrue(ok.safe(), ok.error());
        assertEquals(443, ok.port());

        // Allowlist rejection
        assertFalse(UrlSafety.validateUrl("https://evil.example.com/x", Set.of("youtube.com"), mockPublic).safe());

        // Mixed DNS result (1 public + 1 private) MUST be rejected
        assertFalse(UrlSafety.validateUrl("https://rebind.example.com/", null, mockMixed).safe());

        // Blocked schemes, userinfo, control chars, leading dash
        assertFalse(UrlSafety.validateUrl("file:///etc/passwd", null, mockPublic).safe());
        assertFalse(UrlSafety.validateUrl("ftp://example.com/a", null, mockPublic).safe());
        assertFalse(UrlSafety.validateUrl("https://user:pass@example.com/", null, mockPublic).safe());
        assertFalse(UrlSafety.validateUrl("https://example.com/\r\nInjected", null, mockPublic).safe());
        assertFalse(UrlSafety.validateUrl("-ohttps://example.com/", null, mockPublic).safe());

        // Non-standard IP literals: octal, hex, decimal integer, shorthand
        assertFalse(UrlSafety.validateUrl("http://0177.0.0.1/", null, mockPublic).safe());
        assertFalse(UrlSafety.validateUrl("http://0x7f000001/", null, mockPublic).safe());
        assertFalse(UrlSafety.validateUrl("http://0x7f.0.0.1/", null, mockPublic).safe());
        assertFalse(UrlSafety.validateUrl("http://2130706433/", null, mockPublic).safe());
        assertFalse(UrlSafety.validateUrl("http://127.1/", null, mockPublic).safe());

        // Loopback, private, CGNAT, link-local, metadata, IPv6 ULA/metadata, IPv4-mapped/compatible IPv6
        String[] blockedUrls = {
                "http://127.0.0.1/",
                "http://10.0.0.1/",
                "http://172.16.0.1/",
                "http://192.168.1.1/",
                "http://100.64.0.1/",
                "http://169.254.169.254/latest/meta-data/",
                "http://0.0.0.0/",
                "http://224.0.0.1/",
                "http://[::1]/",
                "http://[::]/",
                "http://[fe80::1]/",
                "http://[fc00::1]/",
                "http://[fd00:ec2::254]/",
                "http://[::ffff:127.0.0.1]/",
                "http://[::ffff:169.254.169.254]/",
                "http://[::ffff:7f00:1]/",
                "http://[::127.0.0.1]/",
                "http://localhost/"
        };
        for (String blocked : blockedUrls) {
            assertFalse(UrlSafety.validateUrl(blocked, null, mockPublic).safe(), "Expected blocked: " + blocked);
        }
    }

    @Test
    void safeEgressProxyBlocksLoopbackPrivateMetadataAndDisallowedPortsWith403() throws Exception {
        try (SafeEgressProxy proxy = new SafeEgressProxy()) {
            assertTrue(proxy.isRunning());
            assertTrue(proxy.getPort() > 0);

            assertProxyReturns403(proxy.getPort(), "CONNECT 127.0.0.1:443 HTTP/1.1\r\nHost: 127.0.0.1:443\r\n\r\n");
            assertProxyReturns403(proxy.getPort(), "CONNECT 169.254.169.254:80 HTTP/1.1\r\nHost: 169.254.169.254:80\r\n\r\n");
            assertProxyReturns403(proxy.getPort(), "CONNECT 192.168.1.10:443 HTTP/1.1\r\nHost: 192.168.1.10:443\r\n\r\n");
            assertProxyReturns403(proxy.getPort(), "CONNECT [::ffff:127.0.0.1]:443 HTTP/1.1\r\nHost: [::ffff:127.0.0.1]:443\r\n\r\n");
            assertProxyReturns403(proxy.getPort(), "CONNECT 93.184.216.34:22 HTTP/1.1\r\nHost: 93.184.216.34:22\r\n\r\n");
            assertProxyReturns403(proxy.getPort(), "GET http://127.0.0.1/admin HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n");
        }
    }

    @Test
    void strictJsonAndJukeboxProtocolValidationAndVizBundleRoundTrip() {
        // StrictJson rejections
        assertThrows(IllegalArgumentException.class, () -> StrictJson.parse("{\"a\":1,\"a\":2}")); // dup key
        assertThrows(IllegalArgumentException.class, () -> StrictJson.parse("{\"a\":1} trailing")); // trailing garbage
        assertThrows(IllegalArgumentException.class, () -> StrictJson.parse("{\"a\":NaN}"));
        assertThrows(IllegalArgumentException.class, () -> StrictJson.parse("{\"a\":Infinity}"));
        assertThrows(IllegalArgumentException.class, () -> StrictJson.parse("{\"a\":01}")); // leading zero
        assertThrows(IllegalArgumentException.class, () -> StrictJson.parseUtf8(new byte[]{(byte) 0xFF, (byte) 0xFE})); // bad UTF-8

        // Nesting depth > 16 rejected
        String deep17 = "[".repeat(17) + "]".repeat(17);
        assertThrows(IllegalArgumentException.class, () -> StrictJson.parse(deep17));
        // Depth 16 accepted
        String deep16 = "[".repeat(16) + "]".repeat(16);
        assertNotNull(StrictJson.parse(deep16));

        // String > 4096 chars rejected
        String hugeStr = "\"" + "a".repeat(4097) + "\"";
        assertThrows(IllegalArgumentException.class, () -> StrictJson.parse(hugeStr));

        // Array > 128 items rejected
        StringBuilder bigArr = new StringBuilder("[");
        for (int i = 0; i < 129; i++) {
            if (i > 0) bigArr.append(',');
            bigArr.append(i);
        }
        bigArr.append(']');
        assertThrows(IllegalArgumentException.class, () -> StrictJson.parse(bigArr.toString()));

        // Non-finite serialization rejected
        assertThrows(IllegalArgumentException.class, () -> StrictJson.stringify(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> StrictJson.stringify(Double.POSITIVE_INFINITY));

        // Envelope round-trip + model serialization
        PlayerJukeboxSettings settings = PlayerJukeboxSettings.defaults();
        TrackMeta track = new TrackMeta("t1", HASH_A, HASH_B, "Title", "Artist", 180_000L, "yt:abc", "opus", "itunes", 1700L);
        Album album = new Album("alb1", "Favorites", List.of("t1"), HASH_B, 1700L, 1701L);
        ListeningEntry entry = new ListeningEntry(
                SUB_A, "PlayerA", "sess-1", SUB_A, "PlayerA", "Title", "Artist", HASH_B, true,
                new byte[]{10, 20, 30, 40, 50, 60, 70, (byte) 200}
        );
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("settings", JukeboxProtocol.settingsToMap(settings));
        fields.put("track", JukeboxProtocol.trackMetaToMap(track));
        fields.put("album", JukeboxProtocol.albumToMap(album));
        fields.put("entry", JukeboxProtocol.listeningEntryToMap(entry));
        byte[] encoded = JukeboxProtocol.encodeEnvelope("HELLO_ACK", fields);
        JukeboxProtocol.Envelope decoded = JukeboxProtocol.decodeEnvelope(encoded);
        assertEquals(JukeboxProtocol.PROTOCOL_VERSION, decoded.version());
        assertEquals("HELLO_ACK", decoded.op());
        assertEquals(settings, JukeboxProtocol.settingsFromMap(StrictJson.requireObject(decoded.payload(), "settings")));
        assertEquals(track, JukeboxProtocol.trackMetaFromMap(StrictJson.requireObject(decoded.payload(), "track")));
        assertEquals(album, JukeboxProtocol.albumFromMap(StrictJson.requireObject(decoded.payload(), "album")));
        assertEquals(entry, JukeboxProtocol.listeningEntryFromMap(StrictJson.requireObject(decoded.payload(), "entry")));

        // Oversized frame rejected
        assertThrows(IllegalArgumentException.class,
                () -> JukeboxProtocol.decodeEnvelope(new byte[JukeboxProtocol.MAX_FRAME_BYTES + 1]));

        // VizBundle binary codec round-trip
        byte[][] frames = new byte[4][16];
        for (int f = 0; f < 4; f++) {
            for (int b = 0; b < 16; b++) {
                frames[f][b] = (byte) ((f * 31 + b * 13) & 0xFF);
            }
        }
        int sessHash = JukeboxProtocol.hashSessionId("session-alpha-1");
        JukeboxProtocol.VizBundle bundle = new JukeboxProtocol.VizBundle(sessHash, 123_450L, 50, 215, frames);
        byte[] vizBytes = JukeboxProtocol.encodeVizBundle(bundle);
        assertTrue(JukeboxProtocol.isVizBundleFrame(vizBytes));
        assertEquals(JukeboxProtocol.VIZ_HEADER_BYTES + 4 * 16, vizBytes.length);
        assertEquals(bundle, JukeboxProtocol.decodeVizBundle(vizBytes));

        // VizBundle rejections: bad magic, >8 frames, truncated
        byte[] badMagic = vizBytes.clone();
        badMagic[0] = 0x00;
        assertThrows(IllegalArgumentException.class, () -> JukeboxProtocol.decodeVizBundle(badMagic));
        byte[] truncated = java.util.Arrays.copyOf(vizBytes, vizBytes.length - 1);
        assertThrows(IllegalArgumentException.class, () -> JukeboxProtocol.decodeVizBundle(truncated));
        assertThrows(IllegalArgumentException.class,
                () -> new JukeboxProtocol.VizBundle(sessHash, 0L, 50, 0, new byte[9][16]));
    }

    private static void assertProxyReturns403(int port, String rawRequest) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(rawRequest.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            String statusLine = reader.readLine();
            assertNotNull(statusLine, "Proxy should return an HTTP status line");
            assertTrue(statusLine.contains("403"), "Expected 403 Forbidden, got: " + statusLine);
        }
    }
}
