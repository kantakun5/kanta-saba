package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DiscordCdnUrlsBridgeTest {
    @Test
    void matchesGatewayHostRules() {
        assertTrue(DiscordCdnUrls.reject("https://cdn.discordapp.com/attachments/1/2/a.png?ex=1").isEmpty());
        assertEquals("BAD_HOST", DiscordCdnUrls.reject("https://evil.example/a.png").orElseThrow());
        assertEquals("BAD_SCHEME", DiscordCdnUrls.reject("http://cdn.discordapp.com/attachments/1/2/a.png").orElseThrow());
        assertEquals("BAD_HOST", DiscordCdnUrls.reject("https://127.0.0.1/a.png").orElseThrow());
    }
}

class DiscordAttachmentFilterTest {
    private static DiscordAttachmentFilter.View png(String url) {
        return new DiscordAttachmentFilter.View(url, "a.png", "image/png", 100, true);
    }

    @Test
    void keepsLinkedDiscordPng() {
        List<DiscordAttachmentFilter.View> selected =
                DiscordAttachmentFilter.select(
                        List.of(png("https://cdn.discordapp.com/attachments/1/2/a.png")),
                        false,
                        "hello",
                        true);
        assertEquals(1, selected.size());
    }

    @Test
    void dropsUnlinkedWebhookOwnUploadAndUnsafe() {
        assertTrue(
                DiscordAttachmentFilter.select(
                                List.of(png("https://cdn.discordapp.com/attachments/1/2/a.png")),
                                false,
                                "hello",
                                false)
                        .isEmpty());
        assertTrue(
                DiscordAttachmentFilter.select(
                                List.of(png("https://cdn.discordapp.com/attachments/1/2/a.png")),
                                true,
                                "MC:kantatest assetId=abc",
                                true)
                        .isEmpty());
        assertTrue(
                DiscordAttachmentFilter.select(
                                List.of(png("https://evil.example/a.png")), false, "x", true)
                        .isEmpty());
        assertTrue(
                DiscordAttachmentFilter.select(
                                List.of(
                                        new DiscordAttachmentFilter.View(
                                                "https://cdn.discordapp.com/attachments/1/2/a.mp4",
                                                "a.mp4",
                                                "video/mp4",
                                                100,
                                                false)),
                                false,
                                "x",
                                true)
                        .isEmpty());
        assertTrue(
                DiscordAttachmentFilter.select(
                                List.of(
                                        new DiscordAttachmentFilter.View(
                                                "https://cdn.discordapp.com/attachments/1/2/a.png",
                                                "a.png",
                                                "image/png",
                                                DiscordAttachmentFilter.MAX_BYTES + 1,
                                                true)),
                                false,
                                "x",
                                true)
                        .isEmpty());
    }
}

class ImageOfferBookTest {
    @Test
    void dedupesPathAndExpires() {
        ImageOfferBook book = new ImageOfferBook();
        String url = "https://cdn.discordapp.com/attachments/1/2/a.png?ex=111";
        ImageOfferBook.Put first = book.put("Alice", url, 1_000, 500);
        ImageOfferBook.Put again =
                book.put("Alice", "https://cdn.discordapp.com/attachments/1/2/a.png?ex=222", 1_200, 500);
        assertFalse(first.duplicate());
        assertTrue(again.duplicate());
        assertEquals(first.entry().id(), again.entry().id());
        assertTrue(book.get(first.entry().id(), 1_600).isEmpty());
    }

    @Test
    void remembersImportedAsset() {
        ImageOfferBook book = new ImageOfferBook();
        ImageOfferBook.Put put =
                book.put("A", "https://media.discordapp.net/attachments/1/2/a.jpg", 0, 1_000);
        String asset = UUID.randomUUID().toString();
        assertTrue(book.rememberAsset(put.entry().id(), asset));
        assertEquals(asset, book.get(put.entry().id(), 10).orElseThrow().assetId());
    }
}

class RateGateTest {
    @Test
    void blocksTheFourthHitInTheWindow() {
        RateGate gate = new RateGate(3, 10_000);
        assertTrue(gate.allow("p", 0));
        assertTrue(gate.allow("p", 1));
        assertTrue(gate.allow("p", 2));
        assertFalse(gate.allow("p", 3));
        assertTrue(gate.allow("p", 10_001));
    }
}

class MediaOfferFrameTest {
    @Test
    void roundTripsVersionOne() {
        byte[] encoded =
                MediaOfferFrame.encode(
                        new MediaOfferFrame.Offer("abc", "image/png", 4, "tok", "http://127.0.0.1:8787"));
        assertArrayEquals(sampleFrame(), encoded);
        MediaOfferFrame.Offer back = MediaOfferFrame.decode(encoded);
        assertEquals("abc", back.assetId());
        assertEquals("image/png", back.mime());
        assertEquals(4, back.byteLength());
        assertEquals("tok", back.readToken());
        assertEquals("http://127.0.0.1:8787", back.gatewayUrl());
    }

    @Test
    void rejectsOtherVersions() {
        byte[] bad = sampleFrame();
        bad[5] = 2;
        assertThrows(IllegalArgumentException.class, () -> MediaOfferFrame.decode(bad));
    }

    static byte[] sampleFrame() {
        ByteBuffer buf = ByteBuffer.allocate(128);
        buf.putInt(0x464D4441);
        buf.putShort((short) 1);
        put(buf, "abc");
        put(buf, "image/png");
        buf.putInt(4);
        put(buf, "tok");
        put(buf, "http://127.0.0.1:8787");
        byte[] out = new byte[buf.position()];
        buf.flip();
        buf.get(out);
        return out;
    }

    private static void put(ByteBuffer buf, String value) {
        byte[] raw = value.getBytes(StandardCharsets.UTF_8);
        buf.putShort((short) raw.length);
        buf.put(raw);
    }
}

class ImageShowIdTest {
    @Test
    void safeCodeAndUuid() {
        assertEquals("BAD_HOST", ImageIds.safeCode("BAD_HOST"));
        assertEquals("FAIL", ImageIds.safeCode("https://cdn.discordapp.com/a.png"));
        String id = UUID.randomUUID().toString();
        assertEquals(id, ImageIds.canonicalUuid(id));
        assertEquals(null, ImageIds.canonicalUuid("deadbeef"));
        assertTrue(ImageIds.offerId("deadbeef"));
        assertFalse(ImageIds.offerId(id));
    }
}
