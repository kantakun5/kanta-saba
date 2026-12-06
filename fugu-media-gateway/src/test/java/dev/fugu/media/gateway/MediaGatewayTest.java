package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class InspectServiceTest {
    private final InspectService inspect = new InspectService(1024);

    @Test
    void acceptsTinyPng() {
        InspectService.Result r = inspect.inspect(InspectService.tinyPng(), "image/png");
        assertTrue(r.ok());
        assertEquals("OK", r.code());
    }

    @Test
    void rejectsExeMagic() {
        InspectService.Result r = inspect.inspect(InspectService.fakeExe(), "application/octet-stream");
        assertFalse(r.ok());
        assertEquals("BAD_MAGIC", r.code());
    }

    @Test
    void rejectsOversized() {
        byte[] huge = new byte[2048];
        System.arraycopy(InspectService.tinyPng(), 0, huge, 0, InspectService.tinyPng().length);
        InspectService.Result r = inspect.inspect(huge, "image/png");
        assertFalse(r.ok());
        assertEquals("OVERSIZED", r.code());
    }

    @Test
    void rejectsMimeMismatch() {
        InspectService.Result r = inspect.inspect(InspectService.tinyPng(), "image/jpeg");
        assertFalse(r.ok());
        assertEquals("MIME_MISMATCH", r.code());
    }
}

class TokenServiceTest {
    @Test
    void issueAndValidate() {
        TokenService tokens = new TokenService("secret", "deploy-test", 60);
        String token = tokens.issue("player-1", "media-upload");
        assertTrue(tokens.validate(token, "media-upload", "deploy-test").isEmpty());
    }

    @Test
    void parseReturnsClaims() {
        TokenService tokens = new TokenService("secret", "deploy-test", 60);
        String token = tokens.issue("player-1", "media-upload");
        TokenService.ParsedToken parsed = tokens.parse(token, "media-upload", "deploy-test");
        assertTrue(parsed.error().isEmpty());
        assertEquals("player-1", parsed.claims().orElseThrow().subject());
    }

    @Test
    void rejectsWrongDeployment() {
        TokenService tokens = new TokenService("secret", "deploy-a", 60);
        String token = tokens.issue("player-1", "media-upload");
        Optional<String> err = tokens.validate(token, "media-upload", "deploy-b");
        assertEquals("bad_deployment", err.orElseThrow());
    }

    @Test
    void rejectsTamper() {
        TokenService tokens = new TokenService("secret", "deploy-test", 60);
        String token = tokens.issue("player-1", "media-upload");
        StringBuilder tampered = new StringBuilder(token);
        int last = tampered.length() - 1;
        tampered.setCharAt(last, tampered.charAt(last) == 'a' ? 'b' : 'a');
        assertEquals("bad_signature", tokens.validate(tampered.toString(), "media-upload", "deploy-test").orElseThrow());
    }

    @Test
    void rejectsExpired() {
        TokenService tokens = new TokenService("secret", "deploy-test", -5);
        String token = tokens.issue("player-1", "media-upload");
        assertEquals("expired", tokens.validate(token, "media-upload", "deploy-test").orElseThrow());
    }
}

class AssetStoreTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path tmp;

    @Test
    void storesAndConsumesJtiOnce() throws Exception {
        AssetStore store = new AssetStore(tmp);
        assertTrue(store.consumeJti("jti-1"));
        assertFalse(store.consumeJti("jti-1"));
        AssetStore.AssetMeta meta = store.put(InspectService.tinyPng(), "image/png", "player-1");
        assertTrue(store.get(meta.assetId()).isPresent());
        assertEquals("image/png", store.get(meta.assetId()).orElseThrow().mime());
    }

    @Test
    void expiresAndPurges() throws Exception {
        long[] now = {1_000L};
        AssetStore store = new AssetStore(tmp, 10L, () -> now[0]);
        AssetStore.AssetMeta meta = store.put(InspectService.tinyPng(), "image/png", "p");
        assertTrue(store.get(meta.assetId()).isPresent());
        now[0] = 1_020L;
        assertEquals(1, store.purgeExpired());
        assertTrue(store.get(meta.assetId()).isEmpty());
        assertEquals(AssetStore.GoneReason.EXPIRED, store.goneReason(meta.assetId()).orElseThrow());
        assertFalse(java.nio.file.Files.exists(tmp.resolve(meta.assetId() + ".png")));
    }

    @Test
    void explicitDeleteLeavesTombstone() throws Exception {
        AssetStore store = new AssetStore(tmp, 3600L);
        AssetStore.AssetMeta meta = store.put(InspectService.tinyPng(), "image/png", "p");
        assertTrue(store.delete(meta.assetId()));
        assertTrue(store.get(meta.assetId()).isEmpty());
        assertEquals(AssetStore.GoneReason.DELETED, store.goneReason(meta.assetId()).orElseThrow());
        assertFalse(store.delete(meta.assetId()));
    }

    @Test
    void deleteRejectsNonCanonicalAssetIds() throws Exception {
        AssetStore store = new AssetStore(tmp, 3600L);
        assertFalse(store.delete("../escape"));
        assertFalse(store.delete("..\\escape"));
        assertFalse(store.delete("not-a-uuid"));
    }

    @Test
    void rejectsWhenTotalQuotaWouldBeExceeded() throws Exception {
        byte[] png = InspectService.tinyPng();
        AssetStore store =
                new AssetStore(
                        tmp,
                        3600L,
                        () -> System.currentTimeMillis() / 1000L,
                        png.length + 1L);
        store.put(png, "image/png", "p");
        org.junit.jupiter.api.Assertions.assertThrows(
                AssetStore.QuotaExceededException.class,
                () -> store.put(png, "image/png", "p"));
        assertEquals(png.length, store.liveBytes());
    }

    @Test
    void rejectsWhenSubjectQuotaWouldBeExceeded() throws Exception {
        byte[] png = InspectService.tinyPng();
        AssetStore store =
                new AssetStore(
                        tmp,
                        3600L,
                        () -> System.currentTimeMillis() / 1000L,
                        Long.MAX_VALUE,
                        png.length + 1L);
        store.put(png, "image/png", "alice");
        org.junit.jupiter.api.Assertions.assertThrows(
                AssetStore.QuotaExceededException.class,
                () -> store.put(png, "image/png", "alice"));
        store.put(png, "image/png", "bob");
        assertEquals(png.length, store.liveBytesForSubject("alice"));
        assertEquals(png.length, store.liveBytesForSubject("bob"));
    }

    @Test
    void concurrentPutsCannotExceedTheQuota() throws Exception {
        byte[] png = InspectService.tinyPng();
        long max = png.length * 3L;
        AssetStore store =
                new AssetStore(tmp, 3600L, () -> System.currentTimeMillis() / 1000L, max);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i = 0; i < 8; i++) {
                tasks.add(
                        pool.submit(
                                () -> {
                                    try {
                                        store.put(png, "image/png", "p");
                                        return true;
                                    } catch (AssetStore.QuotaExceededException ex) {
                                        return false;
                                    }
                                }));
            }
            int success = 0;
            for (var task : tasks) {
                if (task.get()) {
                    success++;
                }
            }
            assertEquals(3, success);
            assertTrue(store.liveBytes() <= max);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void previewBusyDoesNotBurnOneTimeReadToken() throws Exception {
        TokenService tokens = new TokenService("secret", "dep-test", 60);
        AssetStore store = new AssetStore(tmp, 3600L);
        var img = new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var bos = new java.io.ByteArrayOutputStream();
        assertTrue(javax.imageio.ImageIO.write(img, "png", bos));
        AssetStore.AssetMeta meta = store.put(bos.toByteArray(), "image/png", "viewer");
        GatewayActions.Reply minted = GatewayActions.readToken(tokens, store, meta.assetId(), "viewer");
        assertEquals(200, minted.status());
        String readToken = TokenService.extractString(
                new String(minted.body(), java.nio.charset.StandardCharsets.UTF_8), "readToken");

        var gate = GatewayActions.previewGate();
        int permits = gate.availablePermits();
        gate.acquire(permits);
        try {
            GatewayActions.Reply busy =
                    GatewayActions.previewBytes(tokens, store, "dep-test", meta.assetId(), "Bearer " + readToken);
            assertEquals(429, busy.status());
            assertTrue(new String(busy.body(), java.nio.charset.StandardCharsets.UTF_8).contains("BUSY"));
        } finally {
            gate.release(permits);
        }

        GatewayActions.Reply retry =
                GatewayActions.previewBytes(tokens, store, "dep-test", meta.assetId(), "Bearer " + readToken);
        assertEquals(200, retry.status());
        assertEquals("image/png", retry.contentType());

        GatewayActions.Reply replay =
                GatewayActions.previewBytes(tokens, store, "dep-test", meta.assetId(), "Bearer " + readToken);
        assertEquals(401, replay.status());
        assertTrue(new String(replay.body(), java.nio.charset.StandardCharsets.UTF_8).contains("TOKEN_REPLAY"));
    }
}
