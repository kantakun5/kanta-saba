package dev.fugu.tv.core.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.core.furniture.TvFacing;
import dev.fugu.tv.core.furniture.TvMountType;
import dev.fugu.tv.core.furniture.TvSizeType;
import dev.fugu.tv.core.media.TvMediaReference;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TvProtocolCodecTest {
    private static TvSharedMediaView media(String id, String title) {
        return new TvSharedMediaView(id, TvMediaReference.ServiceCandidate.YOUTUBE, title, 612L, "",
                TvMediaReference.AccessStatus.VERIFIED_PUBLIC, TvMediaReference.Seekability.SEEKABLE);
    }

    private static TvStateAnchorFrame anchor() {
        return new TvStateAnchorFrame("conn-1", "tv-1", 3L, 7L, 2L, 11L, 5L, "world", 1.5d, 64.0d, -2.5d,
                TvFacing.SOUTH, TvSizeType.WIDE_3X2, TvMountType.STAND,
                "123e4567-e89b-12d3-a456-426614174000", "PlayerOne",
                TvStateAnchorFrame.PermissionMode.PUBLIC, TvStateAnchorFrame.PlayState.PLAYING,
                media("dQw4w9WgXcQ", "Title"), 42_000L, 1_700_000_000_000L, 1.0d, 4, 2);
    }

    @Test
    void constantsMatchSpecification() {
        assertEquals("FTV1", TvProtocolConstants.STATE_MAGIC_STRING);
        assertEquals("FTQ1", TvProtocolConstants.QUEUE_MAGIC_STRING);
        assertEquals("FTH1", TvProtocolConstants.HOME_MAGIC_STRING);
        assertEquals("FTK1", TvProtocolConstants.CLOCK_MAGIC_STRING);
        assertEquals("FTC1", TvProtocolConstants.ACTION_MAGIC_STRING);
        assertEquals("fugu:tv_state_s2c", TvProtocolConstants.STATE_CHANNEL);
        assertEquals("fugu:tv_queue_s2c", TvProtocolConstants.QUEUE_CHANNEL);
        assertEquals("fugu:tv_home_s2c", TvProtocolConstants.HOME_CHANNEL);
        assertEquals("fugu:tv_clock_s2c", TvProtocolConstants.CLOCK_S2C_CHANNEL);
        assertEquals("fugu:tv_clock_c2s", TvProtocolConstants.CLOCK_C2S_CHANNEL);
        assertEquals("fugu:tv_action_c2s", TvProtocolConstants.ACTION_CHANNEL);
        assertEquals(28_672, TvProtocolConstants.MAX_STATE_BYTES);
        assertEquals(4_096, TvProtocolConstants.MAX_CLOCK_BYTES);
        assertEquals(16_384, TvProtocolConstants.MAX_ACTION_BYTES);
        assertEquals(0x01, TvProtocolConstants.DIRECTION_S2C);
        assertEquals(0x02, TvProtocolConstants.DIRECTION_C2S);
    }

    @Test
    void stateAnchorRoundTripsWithEightByteHeader() throws Exception {
        TvStateAnchorFrame frame = anchor();
        byte[] encoded = TvProtocolCodec.encodeStateAnchor(frame);
        assertEquals('F', encoded[0]);
        assertEquals('T', encoded[1]);
        assertEquals('V', encoded[2]);
        assertEquals('1', encoded[3]);
        assertEquals(1, encoded[4]);
        assertEquals(0x01, encoded[5]);
        assertEquals(0, encoded[6]);
        assertEquals(0, encoded[7]);
        assertTrue(encoded.length <= TvProtocolConstants.MAX_STATE_BYTES);
        assertEquals(frame, TvProtocolCodec.decodeStateAnchor(encoded));

        TvStateAnchorFrame noMedia = new TvStateAnchorFrame("c", "tv", 0L, 0L, 0L, 0L, 0L, "world",
                0, 0, 0, TvFacing.NORTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                "123e4567-e89b-12d3-a456-426614174000", "", TvStateAnchorFrame.PermissionMode.OWNER_ONLY,
                TvStateAnchorFrame.PlayState.IDLE, null, 0L, 0L, 1.0d, 0, 0);
        assertEquals(noMedia, TvProtocolCodec.decodeStateAnchor(TvProtocolCodec.encodeStateAnchor(noMedia)));
    }

    @Test
    void queueAndHomePagesRoundTripAndEnforceItemCaps() throws Exception {
        TvQueuePageFrame queue = new TvQueuePageFrame("conn-1", "tv-1", 3L, 11L, 0, 2, false,
                List.of(media("a", "A"), media("b", "B")));
        assertEquals(queue, TvProtocolCodec.decodeQueuePage(TvProtocolCodec.encodeQueuePage(queue)));
        assertThrows(IllegalArgumentException.class, () -> new TvQueuePageFrame("c", "tv", 0L, 0L, 0, 51, false,
                repeatMedia(51)));

        TvHomePageFrame home = new TvHomePageFrame("conn-1", "tv-1", 3L, 0, 1, false, "shelf-1", "Shelf", "",
                List.of(media("a", "A")));
        assertEquals(home, TvProtocolCodec.decodeHomePage(TvProtocolCodec.encodeHomePage(home)));
        assertThrows(IllegalArgumentException.class, () -> new TvHomePageFrame("c", "tv", 0L, 0, 21, false, "", "",
                "", repeatMedia(21)));
    }

    @Test
    void clockPingPongDirectionsAreSeparated() throws Exception {
        TvClockPingFrame ping = TvClockPingFrame.ping("p1", 3L, 10_000L, 15_000L);
        byte[] encodedPing = TvProtocolCodec.encodeClockPing(ping);
        assertEquals(0x02, encodedPing[5]);
        assertEquals(ping, TvProtocolCodec.decodeClockPing(encodedPing));
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeClockPong(encodedPing));

        TvClockPongFrame pong = TvClockPongFrame.pong("p1", 3L, 10_000L, 1_700_000_000_000L, 1_700_000_005_000L);
        byte[] encodedPong = TvProtocolCodec.encodeClockPong(pong);
        assertEquals(0x01, encodedPong[5]);
        assertEquals(pong, TvProtocolCodec.decodeClockPong(encodedPong));
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeClockPing(encodedPong));
    }

    @Test
    void clientActionsRoundTripIncludingPurchaseWithoutTvId() throws Exception {
        TvPlaybackAction playback = TvPlaybackAction.seek("tv-1", "req-1", 9L, 123_000L);
        assertEquals(playback, TvProtocolCodec.decodeClientAction(TvProtocolCodec.encodeClientAction(playback)));

        TvSyncQueryAction sync = new TvSyncQueryAction("tv-1", "req-2", 7L);
        assertEquals(sync, TvProtocolCodec.decodeClientAction(TvProtocolCodec.encodeClientAction(sync)));

        TvPurchaseAction.RequestQuote quote = new TvPurchaseAction.RequestQuote(
                "req-q", "123e4567-e89b-12d3-a456-426614174000", "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, 500_000L);
        assertEquals(quote, TvProtocolCodec.decodeClientAction(TvProtocolCodec.encodeClientAction(quote)));

        TvPurchaseAction.SubmitOrder submit = new TvPurchaseAction.SubmitOrder(
                "req-s", "123e4567-e89b-12d3-a456-426614174000", "order-1", "quote-1", "fugu_tv:tv_small_1x1", 1,
                "fugu_coin", 2, 500_000L, "cat-1", "fp-1", 1_700_000_100_000L);
        assertEquals(submit, TvProtocolCodec.decodeClientAction(TvProtocolCodec.encodeClientAction(submit)));

        TvPurchaseAction.QueryOrderStatus query = new TvPurchaseAction.QueryOrderStatus(
                "req-q2", "123e4567-e89b-12d3-a456-426614174000", "order-1");
        assertEquals(query, TvProtocolCodec.decodeClientAction(TvProtocolCodec.encodeClientAction(query)));

        // Playback with a blank tvId is structurally refused.
        assertThrows(IllegalArgumentException.class,
                () -> new TvPlaybackAction("", "r", TvPlaybackAction.PlaybackCommand.PLAY, 0L, 0L, 1.0d));
    }

    @Test
    void rejectsWrongMagicWrongDirectionVersionFlagsAndReserved() throws Exception {
        byte[] good = TvProtocolCodec.encodeStateAnchor(anchor());

        byte[] treasury = good.clone();
        System.arraycopy("FTA1".getBytes(StandardCharsets.US_ASCII), 0, treasury, 0, 4);
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(treasury));

        byte[] retired = good.clone();
        System.arraycopy("FTS1".getBytes(StandardCharsets.US_ASCII), 0, retired, 0, 4);
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(retired));

        byte[] wrongChannelMagic = good.clone();
        System.arraycopy("FTQ1".getBytes(StandardCharsets.US_ASCII), 0, wrongChannelMagic, 0, 4);
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(wrongChannelMagic));

        byte[] wrongDirection = good.clone();
        wrongDirection[5] = 0x02;
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(wrongDirection));

        byte[] c2sActionThroughStateDecoder = TvProtocolCodec.encodeClientAction(
                TvPlaybackAction.seek("tv-1", "r", 1L, 0L));
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(c2sActionThroughStateDecoder));
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeClientAction(good));

        byte[] badVersion = good.clone();
        badVersion[4] = 2;
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(badVersion));

        byte[] badFlags = good.clone();
        badFlags[6] = 1;
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(badFlags));

        byte[] badReserved = good.clone();
        badReserved[7] = 1;
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(badReserved));

        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(new byte[] {'F', 'T'}));
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(null));
        byte[] truncated = new byte[good.length - 1];
        System.arraycopy(good, 0, truncated, 0, truncated.length);
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(truncated));
        byte[] trailing = new byte[good.length + 1];
        System.arraycopy(good, 0, trailing, 0, good.length);
        trailing[good.length] = 'x';
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(trailing));
    }

    @Test
    void rejectsForbiddenKeysSignedUrlsUnknownFieldsAndMalformedJsonOnDecode() throws Exception {
        byte[] good = TvProtocolCodec.encodeStateAnchor(anchor());
        String body = new String(good, TvProtocolConstants.HEADER_BYTES,
                good.length - TvProtocolConstants.HEADER_BYTES, StandardCharsets.UTF_8);

        String withSecretKey = body.substring(0, body.length() - 1) + ",\"accessToken\":\"abc\"}";
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(withHeader(good, withSecretKey)));

        String withUnknownField = body.substring(0, body.length() - 1) + ",\"mystery\":1}";
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(withHeader(good, withUnknownField)));

        String signedThumb = body.replace("\"thumbnailUrlOrEmpty\":\"\"",
                "\"thumbnailUrlOrEmpty\":\"https://cdn.example.com/t.jpg?X-Amz-Signature=deadbeef\"");
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(withHeader(good, signedThumb)));

        String malformed = body.replace("\"tvId\":\"tv-1\"", "\"tvId\":123");
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(withHeader(good, malformed)));

        String duplicate = body.replace("\"tvId\":\"tv-1\"", "\"tvId\":\"a\",\"tvId\":\"b\"");
        assertThrows(IOException.class, () -> TvProtocolCodec.decodeStateAnchor(withHeader(good, duplicate)));
    }

    @Test
    void safetyGuardRejectsForbiddenKeysAndSignedParamsOnEncodeToo() {
        TvSharedMediaView signed = new TvSharedMediaView("id", TvMediaReference.ServiceCandidate.DIRECT_MEDIA,
                "t", 1L, "https://cdn.example.com/t.jpg?sig=abc",
                TvMediaReference.AccessStatus.UNVERIFIED, TvMediaReference.Seekability.UNKNOWN);
        TvQueuePageFrame frame = new TvQueuePageFrame("c", "tv", 0L, 0L, 0, 1, false, List.of(signed));
        assertThrows(IllegalArgumentException.class, () -> TvProtocolCodec.encodeQueuePage(frame));

        TvSharedMediaView ok = new TvSharedMediaView("id", TvMediaReference.ServiceCandidate.DIRECT_MEDIA,
                "t", 1L, "https://cdn.example.com/t.jpg?w=640",
                TvMediaReference.AccessStatus.UNVERIFIED, TvMediaReference.Seekability.UNKNOWN);
        TvQueuePageFrame okFrame = new TvQueuePageFrame("c", "tv", 0L, 0L, 0, 1, false, List.of(ok));
        assertThrows(NullPointerException.class, () -> TvProtocolCodec.encodeQueuePage(null));
        // only guard-level check here (encode itself is exercised above via the signed case)
        TvPayloadSafetyGuard.validateForEncode(java.util.Map.of("items",
                java.util.List.of(java.util.Map.of("thumbnailUrlOrEmpty", ok.thumbnailUrlOrEmpty()))));

        assertThrows(IllegalArgumentException.class, () -> TvPayloadSafetyGuard.validateForEncode(
                java.util.Map.of("oauthToken", "x")));
        assertThrows(IllegalArgumentException.class, () -> TvPayloadSafetyGuard.validateForDecode(
                java.util.Map.of("url", "https://cdn.example.com/v.mp4?access_token=x")));
    }

    @Test
    void safetyGuardAllowsOrdinaryTitlesMentioningUrls() throws Exception {
        // Free-text titles that merely mention a harmless URL (or a bare scheme) pass.
        TvPayloadSafetyGuard.validateForEncode(java.util.Map.of("title", "How https://example.com works"));
        TvPayloadSafetyGuard.validateForEncode(java.util.Map.of("title", "URL解説 http:// の仕組み"));
        TvPayloadSafetyGuard.validateForEncode(java.util.Map.of("title", "see (https://example.com/a.png)."));
        TvPayloadSafetyGuard.validateForEncode(java.util.Map.of("title", "plain title without any url"));

        // The same freedom applies at codec level: a normal title round-trips.
        TvSharedMediaView titled = new TvSharedMediaView("id", TvMediaReference.ServiceCandidate.YOUTUBE,
                "How https://example.com works", 1L, "",
                TvMediaReference.AccessStatus.UNVERIFIED, TvMediaReference.Seekability.UNKNOWN);
        TvQueuePageFrame frame = new TvQueuePageFrame("c", "tv", 0L, 0L, 0, 1, false, List.of(titled));
        assertEquals(frame, TvProtocolCodec.decodeQueuePage(TvProtocolCodec.encodeQueuePage(frame)));
    }

    @Test
    void safetyGuardRejectsUserinfoFragmentAndCloudSignedParamsEverywhere() {
        // userinfo in dedicated URL keys and in free-text titles
        assertThrows(IllegalArgumentException.class, () -> TvPayloadSafetyGuard.validateForEncode(
                java.util.Map.of("url", "https://user:pass@cdn.example.com/a.png")));
        assertThrows(IllegalArgumentException.class, () -> TvPayloadSafetyGuard.validateForEncode(
                java.util.Map.of("url", "https://token@cdn.example.com/a.png")));
        assertThrows(IllegalArgumentException.class, () -> TvPayloadSafetyGuard.validateForEncode(
                java.util.Map.of("title", "go https://user:pass@cdn.example.com/a.png now")));
        assertThrows(IllegalArgumentException.class, () -> TvPayloadSafetyGuard.validateForEncode(
                java.util.Map.of("thumbnailUrl", "https://cdn.example.com/a.png#access_token=abc")));

        // AWS/S3, CloudFront, GCS and OAuth parameter families (query variants)
        for (String param : List.of(
                "X-Amz-Signature=abc", "X-Amz-Credential=AKID", "X-Amz-Security-Token=t",
                "X-Amz-SignedHeaders=host", "X-Amz-Algorithm=AWS4-HMAC-SHA256", "X-Amz-Date=20260101",
                "X-Amz-Expires=300", "AWSAccessKeyId=AKID", "Signature=abc", "sig=abc",
                "Policy=eyJ", "Key-Pair-Id=K1", "Expires=123", "X-Goog-Signature=abc",
                "X-Goog-Credential=c", "X-Goog-Security-Token=t", "X-Goog-Algorithm=RSA_SHA256",
                "GoogleAccessId=g", "access_token=t", "refresh_token=t", "id_token=t",
                "client_secret=s", "session_token=t", "api_key=k", "token=t", "auth=t",
                "password=p", "secret=s", "key=k")) {
            assertThrows(IllegalArgumentException.class, () -> TvPayloadSafetyGuard.validateForEncode(
                    java.util.Map.of("thumbnailUrlOrEmpty", "https://cdn.example.com/a.png?" + param)), param);
            assertThrows(IllegalArgumentException.class, () -> TvPayloadSafetyGuard.validateForEncode(
                    java.util.Map.of("title", "watch https://cdn.example.com/a.png?" + param + " now")), param);
        }
        // fragment forms, including a '?' inside the fragment
        assertThrows(IllegalArgumentException.class, () -> TvPayloadSafetyGuard.validateForEncode(
                java.util.Map.of("thumbnailUrl", "https://cdn.example.com/a.png#frag?access_token=t")));
        assertThrows(IllegalArgumentException.class, () -> TvPayloadSafetyGuard.validateForEncode(
                java.util.Map.of("title", "x https://cdn.example.com/a.png#refresh_token=t y")));
        // percent-encoded parameter name (%61 = 'a')
        assertThrows(IllegalArgumentException.class, () -> TvPayloadSafetyGuard.validateForEncode(
                java.util.Map.of("url", "https://cdn.example.com/a.png?%61ccess_token=t")));
        // semicolon separators are parameters too
        assertThrows(IllegalArgumentException.class, () -> TvPayloadSafetyGuard.validateForEncode(
                java.util.Map.of("url", "https://cdn.example.com/a.png?w=1;sig=abc")));

        // Codec-level encode rejection for a signed thumbnail URL
        TvSharedMediaView signed = new TvSharedMediaView("id", TvMediaReference.ServiceCandidate.DIRECT_MEDIA,
                "ordinary title", 1L, "https://cdn.example.com/t.jpg?X-Goog-Signature=abc",
                TvMediaReference.AccessStatus.UNVERIFIED, TvMediaReference.Seekability.UNKNOWN);
        assertThrows(IllegalArgumentException.class, () -> TvProtocolCodec.encodeQueuePage(
                new TvQueuePageFrame("c", "tv", 0L, 0L, 0, 1, false, List.of(signed))));
    }

    @Test
    void redactedSecretNeverRendersItsValue() {
        TvRedactedSecret secret = TvRedactedSecret.of("super-secret-value");
        assertEquals("<REDACTED>", secret.toString());
        assertTrue(secret.isPresent());
        assertTrue(secret.matches("super-secret-value"));
    }

    @Test
    void queuePaginationSplitsByRealEncodedSizeAndRejectsSingleOversizedItem() throws Exception {
        List<TvSharedMediaView> many = new ArrayList<>();
        String bigTitle = "x".repeat(3_000);
        for (int i = 0; i < 40; i++) {
            many.add(media("id-" + i, bigTitle + i));
        }
        List<TvQueuePageFrame> pages = TvQueuePageFrame.paginateQueueToFit("conn-1", "tv-1", 3L, 11L, many);
        assertTrue(pages.size() > 1, "40 large items must split into multiple pages, got " + pages.size());
        int reconstructed = 0;
        for (int i = 0; i < pages.size(); i++) {
            TvQueuePageFrame page = pages.get(i);
            assertEquals(i, page.pageIndex());
            assertEquals(40, page.totalCount());
            assertEquals(i < pages.size() - 1, page.hasMore());
            byte[] encoded = TvProtocolCodec.encodeQueuePage(page);
            assertTrue(encoded.length <= TvProtocolConstants.MAX_QUEUE_BYTES, encoded.length + " > limit");
            assertEquals(page, TvProtocolCodec.decodeQueuePage(encoded));
            reconstructed += page.items().size();
        }
        assertEquals(40, reconstructed);

        // 50 small items stay within the 50-item cap across at most a few pages.
        List<TvQueuePageFrame> fifty = TvQueuePageFrame.paginateQueueToFit("conn-1", "tv-1", 3L, 11L,
                repeatMedia(50));
        assertEquals(50, fifty.stream().mapToInt(p -> p.items().size()).sum());

        // A single item that cannot fit a frame is refused, not truncated. Three
        // near-limit 3-byte UTF-8 strings push one item past 28,672 encoded bytes.
        String wide = "あ".repeat(4_000);
        TvSharedMediaView huge = new TvSharedMediaView(wide, TvMediaReference.ServiceCandidate.YOUTUBE, wide, 1L,
                wide, TvMediaReference.AccessStatus.UNVERIFIED, TvMediaReference.Seekability.UNKNOWN);
        assertThrows(IllegalArgumentException.class,
                () -> TvQueuePageFrame.paginateQueueToFit("c", "tv", 0L, 0L, List.of(huge)));
    }

    @Test
    void homePaginationEnforcesTwentyPerPage() throws Exception {
        List<TvHomePageFrame> pages = TvHomePageFrame.paginateHomeToFit("conn-1", "tv-1", 3L, "shelf", "Title", "",
                repeatMedia(45));
        assertEquals(3, pages.size());
        assertEquals(20, pages.get(0).items().size());
        assertEquals(20, pages.get(1).items().size());
        assertEquals(5, pages.get(2).items().size());
        for (TvHomePageFrame page : pages) {
            assertTrue(TvProtocolCodec.encodeHomePage(page).length <= TvProtocolConstants.MAX_HOME_BYTES);
        }
    }

    @Test
    void queuePaginationProbeUsesLongerHasMoreFalseEncodingAtBoundary() throws Exception {
        // Tune a single item so the hasMore=true frame is exactly 28,672 bytes.
        // The hasMore=false frame is one byte longer (28673) and must be rejected
        // as a single oversized item by paginateQueueToFit.
        String wideIdAndThumb = "あ".repeat(3_400);
        String titleBase = "あ".repeat(2_000);
        TvSharedMediaView probeItem = new TvSharedMediaView(wideIdAndThumb,
                TvMediaReference.ServiceCandidate.DIRECT_MEDIA, titleBase, 1L, wideIdAndThumb,
                TvMediaReference.AccessStatus.UNVERIFIED, TvMediaReference.Seekability.UNKNOWN);
        int baseLen = TvProtocolCodec.encodeQueuePage(
                new TvQueuePageFrame("c", "tv", 0L, 0L, 0, 1, true, List.of(probeItem))).length;
        int needed = TvProtocolConstants.MAX_QUEUE_BYTES - baseLen;
        assertTrue(needed >= 0 && needed <= 2_096,
                "boundary tuning out of range: needed=" + needed + " base=" + baseLen);
        TvSharedMediaView boundaryItem = new TvSharedMediaView(wideIdAndThumb,
                TvMediaReference.ServiceCandidate.DIRECT_MEDIA, titleBase + "x".repeat(needed), 1L,
                wideIdAndThumb, TvMediaReference.AccessStatus.UNVERIFIED,
                TvMediaReference.Seekability.UNKNOWN);
        assertEquals(TvProtocolConstants.MAX_QUEUE_BYTES, TvProtocolCodec.encodeQueuePage(
                new TvQueuePageFrame("c", "tv", 0L, 0L, 0, 1, true, List.of(boundaryItem))).length);
        assertThrows(IOException.class, () -> TvProtocolCodec.encodeQueuePage(
                new TvQueuePageFrame("c", "tv", 0L, 0L, 0, 1, false, List.of(boundaryItem))));
        assertThrows(IllegalArgumentException.class,
                () -> TvQueuePageFrame.paginateQueueToFit("c", "tv", 0L, 0L, List.of(boundaryItem)));
    }

    @Test
    void homePaginationProbeUsesLongerHasMoreFalseEncodingAtBoundary() throws Exception {
        String wideIdAndThumb = "あ".repeat(3_400);
        String titleBase = "あ".repeat(2_000);
        TvSharedMediaView probeItem = new TvSharedMediaView(wideIdAndThumb,
                TvMediaReference.ServiceCandidate.DIRECT_MEDIA, titleBase, 1L, wideIdAndThumb,
                TvMediaReference.AccessStatus.UNVERIFIED, TvMediaReference.Seekability.UNKNOWN);
        int baseLen = TvProtocolCodec.encodeHomePage(
                new TvHomePageFrame("c", "tv", 0L, 0, 1, true, "", "", "", List.of(probeItem))).length;
        int needed = TvProtocolConstants.MAX_HOME_BYTES - baseLen;
        assertTrue(needed >= 0 && needed <= 2_096,
                "boundary tuning out of range: needed=" + needed + " base=" + baseLen);
        TvSharedMediaView boundaryItem = new TvSharedMediaView(wideIdAndThumb,
                TvMediaReference.ServiceCandidate.DIRECT_MEDIA, titleBase + "x".repeat(needed), 1L,
                wideIdAndThumb, TvMediaReference.AccessStatus.UNVERIFIED,
                TvMediaReference.Seekability.UNKNOWN);
        assertEquals(TvProtocolConstants.MAX_HOME_BYTES, TvProtocolCodec.encodeHomePage(
                new TvHomePageFrame("c", "tv", 0L, 0, 1, true, "", "", "", List.of(boundaryItem))).length);
        assertThrows(IOException.class, () -> TvProtocolCodec.encodeHomePage(
                new TvHomePageFrame("c", "tv", 0L, 0, 1, false, "", "", "", List.of(boundaryItem))));
        assertThrows(IllegalArgumentException.class,
                () -> TvHomePageFrame.paginateHomeToFit("c", "tv", 0L, "", "", "", List.of(boundaryItem)));
    }

    @Test
    void protocolConstantsMagicArraysAreDefensivelyCopied() {
        byte[] magic = TvProtocolConstants.stateMagic();
        magic[0] = 'X';
        assertEquals('F', TvProtocolConstants.stateMagic()[0],
                "Mutating a returned magic array must not affect the constants");
        byte[] channelMagic = TvProtocolConstants.magicForChannel(TvProtocolConstants.STATE_CHANNEL);
        channelMagic[0] = 'X';
        assertEquals('F', TvProtocolConstants.magicForChannel(TvProtocolConstants.STATE_CHANNEL)[0]);
        assertTrue(TvProtocolConstants.matchesMagic(TvProtocolConstants.stateMagic(), 0,
                TvProtocolConstants.stateMagic()));
        assertThrows(IllegalArgumentException.class, () -> TvProtocolConstants.verifyMagic(
                new byte[] {'F', 'T', 'Q', '1'}, 0, TvProtocolConstants.stateMagic()));
        assertArrayEquals(new byte[] {'F', 'T', 'V', '1'}, TvProtocolConstants.copyOfMagic(
                TvProtocolConstants.stateMagic()));
    }

    @Test
    void purchaseActionsValidateIdsAndNumericContract() {
        String buyer = "123e4567-e89b-12d3-a456-426614174000";
        // blank correlation ids anywhere
        assertThrows(IllegalArgumentException.class, () -> new TvPurchaseAction.RequestQuote(
                "", buyer, "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, 500_000L));
        assertThrows(IllegalArgumentException.class, () -> new TvPurchaseAction.RequestQuote(
                "r", "", "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, 500_000L));
        assertThrows(IllegalArgumentException.class, () -> new TvPurchaseAction.RequestQuote(
                "r", buyer, " ", 1, "fugu_coin", 2, 500_000L));
        assertThrows(IllegalArgumentException.class, () -> new TvPurchaseAction.RequestQuote(
                "r", buyer, "fugu_tv:tv_small_1x1", 1, "", 2, 500_000L));
        // numeric contract
        assertThrows(IllegalArgumentException.class, () -> new TvPurchaseAction.RequestQuote(
                "r", buyer, "fugu_tv:tv_small_1x1", 0, "fugu_coin", 2, 500_000L));
        assertThrows(IllegalArgumentException.class, () -> new TvPurchaseAction.RequestQuote(
                "r", buyer, "fugu_tv:tv_small_1x1", 1, "fugu_coin", -1, 500_000L));
        assertThrows(IllegalArgumentException.class, () -> new TvPurchaseAction.RequestQuote(
                "r", buyer, "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, -1L));
        // submit order fields
        assertThrows(IllegalArgumentException.class, () -> new TvPurchaseAction.SubmitOrder(
                "r", buyer, "", "q", "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, 500_000L, "cat", "fp", 1L));
        assertThrows(IllegalArgumentException.class, () -> new TvPurchaseAction.SubmitOrder(
                "r", buyer, "o1", "", "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, 500_000L, "cat", "fp", 1L));
        assertThrows(IllegalArgumentException.class, () -> new TvPurchaseAction.SubmitOrder(
                "r", buyer, "o1", "q", "fugu_tv:tv_small_1x1", -2, "fugu_coin", 2, 500_000L, "cat", "fp", 1L));
        assertThrows(IllegalArgumentException.class, () -> new TvPurchaseAction.SubmitOrder(
                "r", buyer, "o1", "q", "fugu_tv:tv_small_1x1", 1, "fugu_coin", -1, 500_000L, "cat", "fp", 1L));
        assertThrows(IllegalArgumentException.class, () -> new TvPurchaseAction.SubmitOrder(
                "r", buyer, "o1", "q", "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, -5L, "cat", "fp", 1L));
        assertThrows(IllegalArgumentException.class, () -> new TvPurchaseAction.SubmitOrder(
                "r", buyer, "o1", "q", "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, 500_000L, "", "fp", 1L));
        assertThrows(IllegalArgumentException.class, () -> new TvPurchaseAction.QueryOrderStatus(
                "r", buyer, ""));
        assertThrows(IllegalArgumentException.class, () -> new TvPurchaseAction.QueryOrderStatus(
                null, buyer, "o1"));
        // valid boundary values pass
        new TvPurchaseAction.RequestQuote("r", buyer, "sku", 1, "fugu_coin", 0, 0L);
        new TvPurchaseAction.SubmitOrder("r", buyer, "o1", "q", "sku", 1, "fugu_coin", 0, 0L, "cat", "fp", 0L);
        new TvPurchaseAction.QueryOrderStatus("r", buyer, "o1");
    }

    private static byte[] withHeader(byte[] template, String body) {
        byte[] bodyBytes = body.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[8 + bodyBytes.length];
        System.arraycopy(template, 0, out, 0, 8);
        System.arraycopy(bodyBytes, 0, out, 8, bodyBytes.length);
        return out;
    }

    private static List<TvSharedMediaView> repeatMedia(int count) {
        List<TvSharedMediaView> items = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            items.add(media("id-" + i, "Title " + i));
        }
        return items;
    }
}
