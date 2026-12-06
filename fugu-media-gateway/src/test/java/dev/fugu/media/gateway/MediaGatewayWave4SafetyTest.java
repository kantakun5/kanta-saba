package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for W4-E fugu-media-gateway fixes (BUG-124, BUG-125, BUG-126, BUG-127). */
final class MediaGatewayWave4SafetyTest {
    @Test
    void bug125And126ConsumedJtiPersistsAcrossRestartAndNeverClearsLiveEntries(@TempDir Path dir)
            throws Exception {
        AtomicLong now = new AtomicLong(1_000L);
        AssetStore store = new AssetStore(dir, 3600L, now::get, Long.MAX_VALUE, Long.MAX_VALUE, 2);
        assertTrue(store.consumeJti("jti-1", 1_300L));
        assertTrue(store.consumeJti("jti-2", 1_500L));
        // At capacity (2), live entries must NOT be cleared; new token fails closed and old stays blocked.
        assertFalse(store.consumeJti("jti-3", 1_500L));
        assertFalse(store.consumeJti("jti-1", 1_300L));

        // Simulate gateway restart within TTL: consumed JTIs remain blocked.
        AssetStore restarted = new AssetStore(dir, 3600L, now::get, Long.MAX_VALUE, Long.MAX_VALUE, 2);
        assertFalse(restarted.consumeJti("jti-1", 1_300L));
        assertFalse(restarted.consumeJti("jti-2", 1_500L));

        // Advance past jti-1 expiry: only jti-1 prunes, freeing capacity while jti-2 remains blocked.
        now.set(1_350L);
        assertFalse(restarted.consumeJti("jti-2", 1_500L));
        assertTrue(restarted.consumeJti("jti-3", 1_600L));
    }

    @Test
    void bug127GifFrameBoundsRejectsImageBombBeforeRead() {
        assertEquals("EDGE", GifPreview.validateFrameBounds(65535, 65535, 0, 0, 0L));
        assertEquals("TOO_MANY_PIXELS", GifPreview.validateFrameBounds(4000, 4000, 0, 0, 0L));
        assertEquals(
                "TOO_MANY_PIXELS",
                GifPreview.validateFrameBounds(
                        1000, 1000, 0, 0, GifPreview.MAX_CUMULATIVE_PIXELS - 100L));
        assertEquals("BAD_IMAGE", GifPreview.validateFrameBounds(10, 10, -1, 0, 0L));

        // Crafted GIF: 1x1 logical screen with two frames, frame 2 claiming 65535x65535 ImageDescriptor.
        byte[] bomb = craftedGifBomb();
        PreviewPng.Result res = GifPreview.encode(bomb, true);
        assertFalse(res.ok());
        assertNotNull(res.code());
    }

    @Test
    void bug124DispatchEnforcesRequestDeadlineAndClosesStalledExchange() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor();
        CountDownLatch closed = new CountDownLatch(1);
        AtomicBoolean closedFlag = new AtomicBoolean(false);
        HttpExchange stub =
                new HttpExchange() {
                    @Override public Headers getRequestHeaders() { return new Headers(); }
                    @Override public Headers getResponseHeaders() { return new Headers(); }
                    @Override public URI getRequestURI() { return URI.create("/v1/token"); }
                    @Override public String getRequestMethod() { return "POST"; }
                    @Override public HttpContext getHttpContext() { return null; }
                    @Override public void close() { closedFlag.set(true); closed.countDown(); }
                    @Override public InputStream getRequestBody() { return InputStream.nullInputStream(); }
                    @Override public OutputStream getResponseBody() { return OutputStream.nullOutputStream(); }
                    @Override public void sendResponseHeaders(int rCode, long responseLength) {}
                    @Override public InetSocketAddress getRemoteAddress() { return null; }
                    @Override public int getResponseCode() { return 0; }
                    @Override public InetSocketAddress getLocalAddress() { return null; }
                    @Override public String getProtocol() { return "HTTP/1.1"; }
                    @Override public Object getAttribute(String name) { return null; }
                    @Override public void setAttribute(String name, Object value) {}
                    @Override public void setStreams(InputStream i, OutputStream o) {}
                    @Override public HttpPrincipal getPrincipal() { return null; }
                };
        try {
            MediaGatewayMain.dispatch(
                    stub,
                    pool,
                    watchdog,
                    80L,
                    ex -> {
                        try {
                            closed.await(2, TimeUnit.SECONDS);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                    });
            assertTrue(closedFlag.get());
        } finally {
            pool.shutdownNow();
            watchdog.shutdownNow();
        }
    }

    private static byte[] craftedGifBomb() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // Header GIF89a
        out.writeBytes(new byte[] {'G', 'I', 'F', '8', '9', 'a'});
        // Logical Screen Descriptor: 1x1, GCT flag (2 entries), bg=0, aspect=0
        out.writeBytes(new byte[] {1, 0, 1, 0, (byte) 0x80, 0, 0});
        // Global Color Table (2 * 3 bytes)
        out.writeBytes(new byte[] {0, 0, 0, (byte) 255, (byte) 255, (byte) 255});
        // Frame 1: valid 1x1
        out.writeBytes(new byte[] {0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, 0x44, 0x01, 0});
        // Frame 2: 65535x65535 ImageDescriptor bomb
        out.writeBytes(
                new byte[] {
                    0x2C, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0, 2, 2, 0x44, 0x01, 0
                });
        // Trailer
        out.write(0x3B);
        return out.toByteArray();
    }
}
