package dev.fugu.cooking.pack;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.api.pack.UnifiedResourcePackService;
import dev.fugu.cooking.core.CookingConfig;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CookingResourcePackServiceTest {
    @TempDir
    Path temp;

    @Test
    void portResolutionFollowsSlotMapping() {
        assertEquals(8171, CookingResourcePackService.resolvePort(0, 1123));
        assertEquals(8271, CookingResourcePackService.resolvePort(0, 1124));
        assertEquals(8371, CookingResourcePackService.resolvePort(0, 1125));
        assertEquals(8171, CookingResourcePackService.resolvePort(0, 25565));
        assertEquals(9001, CookingResourcePackService.resolvePort(9001, 1124));
    }

    @Test
    void httpHostingServesZipAndFallsBackToEphemeralWhenPortBusy() throws Exception {
        Path zip = temp.resolve("resourcepacks/FuguCooking3D.zip");
        Files.createDirectories(zip.getParent());
        byte[] payload = "PK\u0003\u0004dummy-cooking-pack".getBytes(StandardCharsets.UTF_8);
        Files.write(zip, payload);

        CookingConfig cfg = CookingConfig.defaults();
        try (CookingResourcePackService first = new CookingResourcePackService(cfg, temp, 1125, null)) {
            first.start();
            assertTrue(first.enabled());
            assertFalse(first.isDelegatedToUnified(), "no unified host in a plain unit test");
            int port1 = first.boundPort();
            assertTrue(port1 > 0);

            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<byte[]> resp = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port1 + "/FuguCooking3D.zip")).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, resp.statusCode());
            assertEquals("application/zip", resp.headers().firstValue("Content-Type").orElse(""));
            assertArrayEquals(payload, resp.body());
            assertEquals(CookingResourcePackService.toHex(CookingResourcePackService.sha1(payload)), first.sha1Hex());

            // Second server on same serverPort falls back cleanly to ephemeral port if 8371 is occupied by first
            try (CookingResourcePackService second = new CookingResourcePackService(cfg, temp, 1125, null)) {
                second.start();
                assertTrue(second.enabled());
                assertTrue(second.boundPort() > 0);
                assertNotEquals(port1, second.boundPort());
                HttpResponse<byte[]> resp2 = client.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + second.boundPort() + "/FuguCooking3D.zip")).GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, resp2.statusCode());
                assertArrayEquals(payload, resp2.body());
            }
        }
    }

    @Test
    void delegatesToUnifiedHostWhenActiveWithoutOpeningOwnPort() throws Exception {
        // No pack zip is created on purpose: delegation must not need (or host) one.
        FakeUnified unified = new FakeUnified(true);
        Supplier<UnifiedResourcePackService> loader = () -> unified;
        CookingConfig cfg = CookingConfig.defaults();
        try (CookingResourcePackService service = newService(cfg, 1125, loader)) {
            service.start();
            assertTrue(service.isDelegatedToUnified());
            assertTrue(service.enabled());
            assertEquals(unified.port, service.boundPort());
            assertEquals(unified.url, service.downloadUrl());
            assertEquals(unified.sha1, service.sha1Hex());

            UUID playerId = UUID.randomUUID();
            service.sendTo(stubPlayer(playerId));
            assertEquals(List.of(playerId), unified.sent, "sendTo delegates to unified.sendToPlayer");
        }
    }

    @Test
    void fallsBackToOwnHttpHostWhenUnifiedIsNullOrInactive() throws Exception {
        Path zip = temp.resolve("resourcepacks/FuguCooking3D.zip");
        Files.createDirectories(zip.getParent());
        byte[] payload = "PK\u0003\u0004fallback-pack".getBytes(StandardCharsets.UTF_8);
        Files.write(zip, payload);
        CookingConfig cfg = CookingConfig.defaults();

        assertFallbackHostsOwnPack(cfg, () -> null, "null unified");

        FakeUnified inactive = new FakeUnified(false);
        assertFallbackHostsOwnPack(cfg, () -> inactive, "inactive unified");
        assertTrue(inactive.sent.isEmpty(), "inactive unified never receives sendToPlayer");
    }

    @Test
    void unifiedActiveToInactiveWithoutZipCleansToDisabledWithoutStaleState() throws Exception {
        // No ZIP on disk: delegation at startup needs none, so this isolates the transition.
        FakeUnified unified = new FakeUnified(true);
        try (CookingResourcePackService service = newService(CookingConfig.defaults(), 1123, () -> unified)) {
            service.start();
            assertTrue(service.isDelegatedToUnified());
            assertTrue(service.enabled());
            assertEquals(unified.url, service.downloadUrl());
            assertEquals(unified.port, service.boundPort());
            assertEquals(unified.sha1, service.sha1Hex());

            UUID playerId = UUID.randomUUID();
            service.sendTo(stubPlayer(playerId));
            assertEquals(List.of(playerId), unified.sent);

            // Unified host stops after startup: no stale URL/port/sha may survive anywhere.
            unified.setActive(false);
            assertFalse(service.enabled(), "inactive unified must not report enabled without a fallback");
            assertFalse(service.isDelegatedToUnified());
            assertEquals("", service.downloadUrl(), "stale unified URL must not be returned");
            assertEquals(0, service.boundPort(), "stale unified port must not be returned");
            assertEquals("", service.sha1Hex(), "stale unified sha1 must not be returned");
            service.sendTo(stubPlayer(UUID.randomUUID()));
            assertEquals(List.of(playerId), unified.sent, "sendTo is a no-op once cleanly disabled");
        }
    }

    @Test
    void unifiedActiveToInactiveWithZipFallsBackToOwnHttpHost() throws Exception {
        Path zip = temp.resolve("resourcepacks/FuguCooking3D.zip");
        Files.createDirectories(zip.getParent());
        byte[] payload = "PK\u0003\u0004own-fallback-after-inactive".getBytes(StandardCharsets.UTF_8);
        Files.write(zip, payload);
        FakeUnified unified = new FakeUnified(true);
        try (CookingResourcePackService service = newService(CookingConfig.defaults(), 1123, () -> unified)) {
            service.start();
            assertTrue(service.isDelegatedToUnified());
            assertEquals(unified.url, service.downloadUrl());

            unified.setActive(false);
            assertFalse(service.isDelegatedToUnified(), "inactive transition leaves delegation");
            assertTrue(service.enabled(), "existing own ZIP is hosted as fallback");
            int port = service.boundPort();
            assertTrue(port > 0);
            assertNotEquals(unified.port, port);
            assertFalse(service.downloadUrl().isBlank());
            assertFalse(service.downloadUrl().contains("unified.test"), "fallback URL is the own host URL");
            assertEquals(
                    CookingResourcePackService.toHex(CookingResourcePackService.sha1(payload)),
                    service.sha1Hex());

            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<byte[]> resp = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/FuguCooking3D.zip")).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, resp.statusCode());
            assertArrayEquals(payload, resp.body(), "own fallback serves the ZIP bytes");
            assertDoesNotThrow(() -> service.sendTo(stubPlayer(UUID.randomUUID())));
            assertTrue(unified.sent.isEmpty(), "inactive unified never receives sendToPlayer");
        }
    }

    @Test
    void unifiedInactiveToActiveRedelagatesViaRefreshAndViaRestart() throws Exception {
        Path zip = temp.resolve("resourcepacks/FuguCooking3D.zip");
        Files.createDirectories(zip.getParent());
        Files.write(zip, "PK\u0003\u0004own-then-unified".getBytes(StandardCharsets.UTF_8));
        FakeUnified unified = new FakeUnified(false);
        try (CookingResourcePackService service = newService(CookingConfig.defaults(), 1124, () -> unified)) {
            service.start();
            assertFalse(service.isDelegatedToUnified());
            assertTrue(service.enabled(), "own host serves while unified is inactive");
            assertTrue(service.boundPort() > 0);

            // inactive -> active picked up by refreshDelegation(): own host stops, unified wins.
            unified.setActive(true);
            service.refreshDelegation();
            assertTrue(service.isDelegatedToUnified());
            assertTrue(service.enabled());
            assertEquals(unified.url, service.downloadUrl());
            assertEquals(unified.port, service.boundPort());
            assertEquals(unified.sha1, service.sha1Hex());
            UUID playerId = UUID.randomUUID();
            service.sendTo(stubPlayer(playerId));
            assertEquals(List.of(playerId), unified.sent);

            // active -> inactive -> active again, this time via an external start() re-call.
            unified.setActive(false);
            service.refreshDelegation();
            assertFalse(service.isDelegatedToUnified());
            assertTrue(service.enabled(), "own fallback is back after the second inactive transition");
            unified.setActive(true);
            service.start();
            assertTrue(service.isDelegatedToUnified(), "start() re-call re-delegates to the active unified host");
            assertEquals(unified.url, service.downloadUrl());
            assertEquals(unified.port, service.boundPort());
        }
    }

    private void assertFallbackHostsOwnPack(
            CookingConfig cfg, Supplier<UnifiedResourcePackService> loader, String label) throws Exception {
        try (CookingResourcePackService service = newService(cfg, 1123, loader)) {
            service.start();
            assertFalse(service.isDelegatedToUnified(), label);
            assertTrue(service.enabled(), label);
            assertTrue(service.boundPort() > 0, label);
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<byte[]> resp = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + service.boundPort() + "/FuguCooking3D.zip")).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, resp.statusCode(), label);
            assertArrayEquals("PK\u0003\u0004fallback-pack".getBytes(StandardCharsets.UTF_8), resp.body(), label);
            // Own-host sendTo path reaches addResourcePack on the player stub without throwing.
            assertDoesNotThrow(() -> service.sendTo(stubPlayer(UUID.randomUUID())), label);
        }
    }

    private CookingResourcePackService newService(
            CookingConfig cfg, int serverPort, Supplier<UnifiedResourcePackService> loader) {
        // Package-private test constructor (same package dev.fugu.cooking.pack).
        return new CookingResourcePackService(cfg, temp, serverPort, null, loader);
    }

    private static Player stubPlayer(UUID uuid) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> uuid;
                    default -> null;
                });
    }

    private static final class FakeUnified implements UnifiedResourcePackService {
        private boolean active;
        private final String url = "http://unified.test/FuguUnifiedPack.zip";
        private final String sha1 = "0123456789abcdef0123456789abcdef01234567";
        private final int port = 8165;
        private final List<UUID> sent = new ArrayList<>();

        FakeUnified(boolean active) {
            this.active = active;
        }

        void setActive(boolean active) {
            this.active = active;
        }

        @Override
        public boolean isActive() {
            return active;
        }

        @Override
        public boolean sendToPlayer(UUID playerId) {
            sent.add(playerId);
            return true;
        }

        @Override
        public String downloadUrl() {
            return url;
        }

        @Override
        public String sha1Hex() {
            return sha1;
        }

        @Override
        public int boundPort() {
            return port;
        }
    }
}
