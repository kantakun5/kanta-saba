package dev.fugu.paper.pack;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.player.PlayerResourcePackStatusEvent.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class UnifiedResourcePackHostTest {

    @Test
    void resolvesPortsForSlotsExplicitAndInvalidFallbacks() {
        // slot-1 / slot-2 / slot-3 / default
        assertEquals(8165, UnifiedResourcePackHost.resolvePort(0, 1123));
        assertEquals(8265, UnifiedResourcePackHost.resolvePort(0, 1124));
        assertEquals(8365, UnifiedResourcePackHost.resolvePort(0, 1125));
        assertEquals(8165, UnifiedResourcePackHost.resolvePort(0, 25565));

        // Explicit valid port
        assertEquals(9001, UnifiedResourcePackHost.resolvePort(9001, 1123));
        assertEquals(65535, UnifiedResourcePackHost.resolvePort(65535, 1124));

        // Invalid ports fall back to slot mapping
        assertEquals(8165, UnifiedResourcePackHost.resolvePort(-1, 1123));
        assertEquals(8265, UnifiedResourcePackHost.resolvePort(-100, 1124));
        assertEquals(8365, UnifiedResourcePackHost.resolvePort(65536, 1125));
        assertEquals(8165, UnifiedResourcePackHost.resolvePort(70000, 25565));
    }

    @Test
    void joinUrlNormalizesTrailingSlashesAndDeduplicatesPacksPrefix() {
        assertEquals(
                "https://play.example.com/FuguUnifiedPack.zip",
                UnifiedResourcePackHost.joinUrl("https://play.example.com///", "/FuguUnifiedPack.zip"));
        assertEquals(
                "https://play.example.com/packs/FuguUnifiedPack.zip",
                UnifiedResourcePackHost.joinUrl("https://play.example.com/packs", "/packs/FuguUnifiedPack.zip"));
        assertEquals(
                "https://play.example.com/packs/FuguUnifiedPack.zip",
                UnifiedResourcePackHost.joinUrl("https://play.example.com/packs///", "/packs/FuguUnifiedPack.zip"));
        assertEquals(
                "https://play.example.com/packs/FuguUnifiedPack.zip",
                UnifiedResourcePackHost.joinUrl("https://play.example.com/packs/", "///packs/FuguUnifiedPack.zip"));
        assertEquals(
                "https://play.example.com/packs/FuguUnifiedPack.zip",
                UnifiedResourcePackHost.joinUrl("https://play.example.com/packs/", "FuguUnifiedPack.zip"));
        assertEquals(
                "http://127.0.0.1:8165/FuguUnifiedPack.zip",
                UnifiedResourcePackHost.joinUrl("http://127.0.0.1:8165/", "///FuguUnifiedPack.zip"));
        assertEquals("/FuguUnifiedPack.zip", UnifiedResourcePackHost.normalizeHttpPath("   "));
    }

    @Test
    void externalUrlTakesPriorityAndFallsBackToLanHostWhenBlank(@TempDir Path tempDir) throws IOException {
        Path zipPath = tempDir.resolve("FuguUnifiedPack.zip");
        byte[] payload = "PK\u0003\u0004unified-pack-bytes".getBytes(StandardCharsets.UTF_8);
        Files.write(zipPath, payload);

        UnifiedResourcePackHost host = new UnifiedResourcePackHost(null, Logger.getLogger("test"));
        try {
            // 1. External URL configured -> takes priority
            host.startWith(
                    zipPath,
                    0,
                    1123,
                    "https://gateway.example.com/packs///",
                    "/packs/FuguUnifiedPack.zip",
                    "Prompt",
                    false);
            assertTrue(host.isActive());
            assertTrue(host.boundPort() > 0);
            assertEquals("https://gateway.example.com/packs/FuguUnifiedPack.zip", host.downloadUrl());

            // 2. Blank external URL -> falls back to http://<lan>:<boundPort>/<path>
            host.startWith(zipPath, 0, 1123, "", "/FuguUnifiedPack.zip", "Prompt", false);
            assertTrue(host.isActive());
            assertTrue(host.boundPort() > 0);
            assertTrue(host.downloadUrl().startsWith("http://"));
            assertTrue(host.downloadUrl().endsWith(":" + host.boundPort() + "/FuguUnifiedPack.zip"));

            // 3. Busy preferred port -> falls back to ephemeral port
            try (ServerSocket occupied = new ServerSocket(0)) {
                int busyPort = occupied.getLocalPort();
                host.startWith(zipPath, busyPort, 1124, "", "/FuguUnifiedPack.zip", "Prompt", false);
                assertTrue(host.isActive());
                assertTrue(host.boundPort() > 0 && host.boundPort() != busyPort);
            }
        } finally {
            host.stop();
        }
    }

    @Test
    void mirrorToGatewayWritesAtomicallyWithNoLeftoverTempFiles(@TempDir Path tempDir) throws IOException {
        Path gatewayDir = tempDir.resolve("media-gateway").resolve("packs");
        Path target = gatewayDir.resolve("FuguUnifiedPack.zip");
        byte[] v1 = "PK\u0003\u0004version-1".getBytes(StandardCharsets.UTF_8);
        byte[] v2 = "PK\u0003\u0004version-2-updated".getBytes(StandardCharsets.UTF_8);

        UnifiedResourcePackHost.mirrorToGateway(target.toString(), v1);
        assertTrue(Files.isRegularFile(target));
        assertArrayEquals(v1, Files.readAllBytes(target));
        assertNoTempFiles(gatewayDir);

        // Overwrite existing mirrored pack
        UnifiedResourcePackHost.mirrorToGateway(target.toString(), v2);
        assertArrayEquals(v2, Files.readAllBytes(target));
        assertNoTempFiles(gatewayDir);

        // Root path (parent == null) throws IOException cleanly
        Path root = tempDir.toAbsolutePath().getRoot();
        assertThrows(IOException.class, () -> UnifiedResourcePackHost.mirrorToGateway(root.toString(), v1));
    }

    @Test
    void startWithMirrorsToGatewayWhenConfigured(@TempDir Path tempDir) throws IOException {
        Path zipPath = tempDir.resolve("FuguUnifiedPack.zip");
        byte[] payload = "PK\u0003\u0004mirrored-on-start".getBytes(StandardCharsets.UTF_8);
        Files.write(zipPath, payload);
        Path mirrorTarget = tempDir.resolve("gw").resolve("FuguUnifiedPack.zip");

        UnifiedResourcePackHost host = new UnifiedResourcePackHost(null, Logger.getLogger("test"));
        try {
            host.startWith(
                    zipPath,
                    0,
                    1123,
                    "https://gw.example.com/packs",
                    "/FuguUnifiedPack.zip",
                    "Test",
                    false,
                    mirrorTarget.toString());
            assertTrue(host.isActive());
            assertArrayEquals(payload, Files.readAllBytes(mirrorTarget));
            assertNoTempFiles(mirrorTarget.getParent());
        } finally {
            host.stop();
        }
    }

    @Test
    void discardRetriesOncePerPlayerLatch(@TempDir Path tempDir) throws IOException {
        Path zipPath = tempDir.resolve("FuguUnifiedPack.zip");
        Files.write(zipPath, "PK\u0003\u0004dummy".getBytes(StandardCharsets.UTF_8));

        UnifiedResourcePackHost host = new UnifiedResourcePackHost(null, Logger.getLogger("test"));
        UUID playerId = UUID.randomUUID();
        UUID otherPackId = UUID.randomUUID();

        // Disabled host never retries
        assertFalse(host.shouldRetryOnDiscard(playerId, UnifiedResourcePackHost.PACK_ID, Status.DISCARDED));

        host.startWith(zipPath, 0, 1123, "", "/FuguUnifiedPack.zip", "Test", false);
        try {
            // Wrong pack or null inputs ignored
            assertFalse(host.shouldRetryOnDiscard(playerId, otherPackId, Status.DISCARDED));
            assertFalse(host.shouldRetryOnDiscard(null, UnifiedResourcePackHost.PACK_ID, Status.DISCARDED));
            assertFalse(host.shouldRetryOnDiscard(playerId, UnifiedResourcePackHost.PACK_ID, null));

            // Non-DISCARDED statuses do not retry
            assertFalse(host.shouldRetryOnDiscard(playerId, UnifiedResourcePackHost.PACK_ID, Status.DECLINED));
            assertFalse(host.shouldRetryOnDiscard(playerId, UnifiedResourcePackHost.PACK_ID, Status.FAILED_DOWNLOAD));
            assertFalse(host.shouldRetryOnDiscard(playerId, UnifiedResourcePackHost.PACK_ID, Status.ACCEPTED));
            assertFalse(host.shouldRetryOnDiscard(playerId, UnifiedResourcePackHost.PACK_ID, Status.FAILED_RELOAD));
            assertFalse(host.shouldRetryOnDiscard(playerId, UnifiedResourcePackHost.PACK_ID, Status.INVALID_URL));

            // First DISCARDED retries, second is latched false
            assertTrue(host.shouldRetryOnDiscard(playerId, UnifiedResourcePackHost.PACK_ID, Status.DISCARDED));
            assertFalse(host.shouldRetryOnDiscard(playerId, UnifiedResourcePackHost.PACK_ID, Status.DISCARDED));

            // SUCCESSFULLY_LOADED clears latch
            assertFalse(host.shouldRetryOnDiscard(playerId, UnifiedResourcePackHost.PACK_ID, Status.SUCCESSFULLY_LOADED));
            assertTrue(host.shouldRetryOnDiscard(playerId, UnifiedResourcePackHost.PACK_ID, Status.DISCARDED));
            assertFalse(host.shouldRetryOnDiscard(playerId, UnifiedResourcePackHost.PACK_ID, Status.DISCARDED));

            // clearPlayerState clears latch
            host.clearPlayerState(playerId);
            assertTrue(host.shouldRetryOnDiscard(playerId, UnifiedResourcePackHost.PACK_ID, Status.DISCARDED));
            assertFalse(host.shouldRetryOnDiscard(playerId, UnifiedResourcePackHost.PACK_ID, Status.DISCARDED));
        } finally {
            host.stop();
        }
    }

    @Test
    void httpServerServes200OnGetAnd405OnNonGetAndStopClearsState(@TempDir Path tempDir) throws IOException {
        Path zipPath = tempDir.resolve("FuguUnifiedPack.zip");
        byte[] payload = "PK\u0003\u0004http-serve-test-payload".getBytes(StandardCharsets.UTF_8);
        Files.write(zipPath, payload);

        UnifiedResourcePackHost host = new UnifiedResourcePackHost(null, Logger.getLogger("test"));
        try {
            host.startWith(zipPath, 0, 1123, "", "/FuguUnifiedPack.zip", "Test", false);
            assertTrue(host.isActive());
            assertTrue(host.boundPort() > 0);
            assertEquals(UnifiedResourcePackHost.toHex(UnifiedResourcePackHost.sha1(payload)), host.sha1Hex());

            URI uri = URI.create("http://127.0.0.1:" + host.boundPort() + "/FuguUnifiedPack.zip");
            HttpURLConnection getConn = (HttpURLConnection) uri.toURL().openConnection();
            getConn.setRequestMethod("GET");
            assertEquals(200, getConn.getResponseCode());
            assertEquals("application/zip", getConn.getHeaderField("Content-Type"));
            assertEquals(payload.length, getConn.getContentLength());
            assertArrayEquals(payload, getConn.getInputStream().readAllBytes());
            getConn.disconnect();

            HttpURLConnection postConn = (HttpURLConnection) uri.toURL().openConnection();
            postConn.setRequestMethod("POST");
            assertEquals(405, postConn.getResponseCode());
            postConn.disconnect();

            HttpURLConnection headConn = (HttpURLConnection) uri.toURL().openConnection();
            headConn.setRequestMethod("HEAD");
            assertEquals(405, headConn.getResponseCode());
            headConn.disconnect();
        } finally {
            host.stop();
        }

        // Verify stop() cleared all stale state
        assertFalse(host.isActive());
        assertFalse(host.enabled());
        assertEquals(0, host.boundPort());
        assertEquals("", host.downloadUrl());
        assertEquals("", host.sha1Hex());
    }

    @Test
    void reloadDoesNotDoubleSendAndAppliesUpdatedConfig(@TempDir Path tempDir) throws IOException {
        Path zipPath = tempDir.resolve("FuguUnifiedPack.zip");
        Files.write(zipPath, "PK\u0003\u0004reload-test".getBytes(StandardCharsets.UTF_8));

        YamlConfiguration config = new YamlConfiguration();
        config.set("unified-resource-pack.enabled", true);
        config.set("unified-resource-pack.file", zipPath.toAbsolutePath().toString());
        config.set("unified-resource-pack.http-port", 0);
        config.set("unified-resource-pack.public-base-url", "https://v1.example.com/packs");
        config.set("unified-resource-pack.http-path", "/FuguUnifiedPack.zip");
        config.set("unified-resource-pack.prompt", "Prompt V1");
        config.set("unified-resource-pack.required", false);
        config.set("unified-resource-pack.send-on-enable", true);

        AtomicInteger scheduledSends = new AtomicInteger();
        UnifiedResourcePackHost host =
                new UnifiedResourcePackHost(null, Logger.getLogger("test"), scheduledSends::incrementAndGet);
        try {
            // Initial start schedules once
            host.start(config);
            assertTrue(host.isActive());
            assertEquals(1, scheduledSends.get());
            assertEquals("https://v1.example.com/packs/FuguUnifiedPack.zip", host.downloadUrl());
            assertEquals("Prompt V1", host.prompt());

            // Reload with resend=true schedules exactly once (not twice!) and reflects updated config
            config.set("unified-resource-pack.public-base-url", "https://v2.example.com/packs");
            config.set("unified-resource-pack.prompt", "Prompt V2");
            config.set("unified-resource-pack.required", true);
            host.reload(config, true);
            assertTrue(host.isActive());
            assertEquals(2, scheduledSends.get());
            assertEquals("https://v2.example.com/packs/FuguUnifiedPack.zip", host.downloadUrl());
            assertEquals("Prompt V2", host.prompt());
            assertTrue(host.required());

            // Reload with resend=false does not schedule
            host.reload(config, false);
            assertTrue(host.isActive());
            assertEquals(2, scheduledSends.get());
        } finally {
            host.stop();
        }
    }

    private static void assertNoTempFiles(Path dir) throws IOException {
        try (Stream<Path> stream = Files.list(dir)) {
            List<String> tmpFiles = stream
                    .map(p -> p.getFileName().toString())
                    .filter(name -> name.endsWith(".tmp"))
                    .toList();
            assertTrue(tmpFiles.isEmpty(), "Expected no leftover .tmp files, found: " + tmpFiles);
        }
    }
}
