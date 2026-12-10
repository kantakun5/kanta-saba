package dev.fugu.lounge.pack;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.pack.UnifiedResourcePackService;
import dev.fugu.lounge.core.LoungeConfig;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoungeResourcePackServiceTest {

    @Test
    void resolvesAutoPortsAndJoinsUrlsCleanly() {
        assertEquals(8168, LoungeResourcePackService.resolvePort(0, 1123));
        assertEquals(8268, LoungeResourcePackService.resolvePort(0, 1124));
        assertEquals(8368, LoungeResourcePackService.resolvePort(0, 1125));
        assertEquals(8168, LoungeResourcePackService.resolvePort(0, 25565));
        assertEquals(9000, LoungeResourcePackService.resolvePort(9000, 1123));

        assertEquals(
                "https://play.example.com/packs/FuguLounge3D.zip",
                LoungeResourcePackService.joinUrl("https://play.example.com/packs/", "FuguLounge3D.zip"));
    }

    @Test
    void hostsZipComputesSha1RejectsPostAndFallsBackToEphemeralWhenPortBusy(@TempDir Path tempDir)
            throws IOException {
        Path zipPath = tempDir.resolve("FuguLounge3D.zip");
        byte[] payload = "PK\u0003\u0004dummy-zip-content".getBytes(StandardCharsets.UTF_8);
        Files.write(zipPath, payload);

        LoungeResourcePackService svc = new LoungeResourcePackService(null, Logger.getLogger("test"));
        try (ServerSocket occupied = new ServerSocket(0)) {
            int busyPort = occupied.getLocalPort();
            svc.startWith(zipPath, busyPort, 1124, "http://127.0.0.1:" + busyPort, "/FuguLounge3D.zip", "Test", false);
            // Note: because busyPort was occupied, ephemeral port should have been bound (>0 and != busyPort)
            assertTrue(svc.enabled());
            assertTrue(svc.boundPort() > 0 && svc.boundPort() != busyPort);
            assertEquals(LoungeResourcePackService.toHex(LoungeResourcePackService.sha1(payload)), svc.sha1Hex());

            URI uri = URI.create("http://127.0.0.1:" + svc.boundPort() + "/FuguLounge3D.zip");
            HttpURLConnection getConn = (HttpURLConnection) uri.toURL().openConnection();
            getConn.setRequestMethod("GET");
            assertEquals(200, getConn.getResponseCode());
            assertEquals("application/zip", getConn.getHeaderField("Content-Type"));
            byte[] downloaded = getConn.getInputStream().readAllBytes();
            assertArrayEquals(payload, downloaded);
            getConn.disconnect();

            HttpURLConnection postConn = (HttpURLConnection) uri.toURL().openConnection();
            postConn.setRequestMethod("POST");
            assertEquals(405, postConn.getResponseCode());
            postConn.disconnect();
        } finally {
            svc.stop();
        }
        assertFalse(svc.enabled());
    }

    @Test
    void startDelegatingToUnifiedStopsPreviousStandaloneServerAndStopClearsUnified(@TempDir Path tempDir)
            throws IOException {
        Path zipPath = tempDir.resolve("FuguLounge3D.zip");
        Files.write(zipPath, "PK\u0003\u0004dummy-zip".getBytes(StandardCharsets.UTF_8));

        UnifiedResourcePackService stub = new UnifiedResourcePackService() {
            @Override
            public boolean isActive() {
                return true;
            }

            @Override
            public boolean sendToPlayer(UUID playerId) {
                return true;
            }

            @Override
            public String downloadUrl() {
                return "https://example.com/packs/FuguUnifiedPack.zip";
            }

            @Override
            public String sha1Hex() {
                return "abcdef0123456789abcdef0123456789abcdef01";
            }

            @Override
            public int boundPort() {
                return 8165;
            }
        };

        AtomicReference<UnifiedResourcePackService> unifiedRef = new AtomicReference<>(null);
        LoungeResourcePackService svc =
                new LoungeResourcePackService(null, Logger.getLogger("test"), unifiedRef::get);
        try {
            // Start standalone first
            svc.startWith(zipPath, 0, 1123, "", "/FuguLounge3D.zip", "Test", false);
            int standalonePort = svc.boundPort();
            assertTrue(standalonePort > 0);

            // Switch to unified delegation via start(config) -> old standalone server must be closed
            unifiedRef.set(stub);
            svc.start(LoungeConfig.from(new YamlConfiguration()));
            assertTrue(svc.enabled());
            assertEquals("https://example.com/packs/FuguUnifiedPack.zip", svc.downloadUrl());
            assertEquals(8165, svc.boundPort());

            // Verify standalone port can be re-bound (i.e. old HttpServer was stopped)
            try (ServerSocket rebound = new ServerSocket(standalonePort)) {
                assertEquals(standalonePort, rebound.getLocalPort());
            }

            // stop() clears unified delegation
            svc.stop();
            assertFalse(svc.enabled());
            assertEquals(0, svc.boundPort());
        } finally {
            svc.stop();
        }
    }
}
