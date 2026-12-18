package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-221 §3.6 listener isolation: CLI 10-row decision table, program-layer {@code ServerConfig}
 * predicates, live disabled/split HTTP behaviour on the main vs dedicated listeners, and
 * fail-closed rejection of any legacy flag by the product server.
 */
class JukeboxListenerIsolationTest {
    private static final String SECRET = "test-jukebox-isolation-secret-0123456789";
    private static final String DEPLOYMENT = "deploy-jukebox-isolation";
    private static final String HASH =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String SUB = "11111111-2222-3333-4444-555555555555";

    @TempDir Path tmp;

    private HttpClient newClient() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    private MediaGatewayMain.ServerConfig canonical(
            int port, Path jukeboxRoot, int jukeboxPort, boolean legacy, boolean production) {
        return new MediaGatewayMain.ServerConfig(
                port,
                SECRET,
                DEPLOYMENT,
                120L,
                3600L,
                InspectService.DEFAULT_MAX_BYTES,
                256L * 1024L * 1024L,
                32L * 1024L * 1024L,
                false,
                tmp.resolve("packs"),
                tmp.resolve("assets"),
                jukeboxRoot,
                null,
                production,
                8,
                128,
                24,
                64,
                24,
                64,
                30_000L,
                null,
                null,
                jukeboxPort,
                legacy);
    }

    private static void assertRefusal(Executable attempt, String code) {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, attempt);
        assertEquals(code, ex.getMessage());
    }

    @Test
    void serverConfigPredicatesThrowStructuredReasonCodes() {
        Path root = tmp.resolve("jukebox");

        // defaults(...) is the disabled shape; a bare root without a port is refused.
        MediaGatewayMain.ServerConfig disabled =
                MediaGatewayMain.ServerConfig.defaults(
                        0, SECRET, DEPLOYMENT, tmp.resolve("a"), tmp.resolve("p"), null);
        assertEquals(-1, disabled.jukeboxPort());
        assertFalse(disabled.allowLegacySharedJukeboxForTestOnly());
        assertRefusal(
                () ->
                        MediaGatewayMain.ServerConfig.defaults(
                                0, SECRET, DEPLOYMENT, tmp.resolve("a"), tmp.resolve("p"), root),
                "JUKEBOX_SPLIT_PORT_REQUIRED");

        // INVALID_JUKEBOX_PORT: below sentinel, above range, and equal to the main port.
        assertRefusal(() -> canonical(8787, root, -2, false, false), "INVALID_JUKEBOX_PORT");
        assertRefusal(() -> canonical(8787, root, 65536, false, false), "INVALID_JUKEBOX_PORT");
        assertRefusal(() -> canonical(8787, root, 8787, false, false), "INVALID_JUKEBOX_PORT");

        // Legacy predicates (program layer; never selected by the product CLI).
        assertRefusal(
                () -> canonical(8787, root, -1, true, true),
                "LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCTION");
        assertRefusal(
                () -> canonical(8787, root, 0, true, false), "LEGACY_AND_SPLIT_CONFLICT");
        assertRefusal(
                () -> canonical(8787, root, 8786, true, false), "LEGACY_AND_SPLIT_CONFLICT");
        assertRefusal(
                () -> canonical(8787, null, -1, true, false), "LEGACY_JUKEBOX_ROOT_REQUIRED");

        // Split predicates.
        assertRefusal(() -> canonical(8787, null, 0, false, false), "JUKEBOX_ROOT_REQUIRED");
        assertRefusal(() -> canonical(8787, null, 8786, false, false), "JUKEBOX_ROOT_REQUIRED");
        assertRefusal(
                () -> canonical(8787, root, -1, false, false), "JUKEBOX_SPLIT_PORT_REQUIRED");

        // Valid config shapes: disabled, split (0 = ephemeral and explicit). A legacy flag
        // is carried by the config object only so startServer can refuse it fail-closed.
        assertEquals(-1, canonical(8787, null, -1, false, false).jukeboxPort());
        assertEquals(0, canonical(8787, root, 0, false, false).jukeboxPort());
        assertEquals(8786, canonical(8787, root, 8786, false, true).jukeboxPort());
        assertTrue(canonical(8787, root, -1, true, false).allowLegacySharedJukeboxForTestOnly());
    }

    @Test
    void compatConstructorsAndWithMethodsPreserveJukeboxPair() {
        Path root = tmp.resolve("jukebox");
        // Every with* keeps both values, including pool sizes used by older tests.
        MediaGatewayMain.ServerConfig split =
                MediaGatewayMain.ServerConfig.defaults(
                                0, SECRET, DEPLOYMENT, tmp.resolve("a"), tmp.resolve("p"), null)
                        .withSplitJukebox(root, 0);
        assertEquals(root, split.jukeboxRoot());
        assertEquals(0, split.jukeboxPort());
        assertFalse(split.allowLegacySharedJukeboxForTestOnly());
        assertEquals(0, split.withPoolSizes(4, 32, 4, 32).jukeboxPort());
        assertEquals(0, split.withBlocksRoot(tmp.resolve("blocks")).jukeboxPort());
        assertEquals(0, split.withJukeboxStreamDeadlineMs(5_000L).jukeboxPort());
        assertEquals(0, split.withJukeboxPoolSizes(2, 2).jukeboxPort());
        assertEquals(0, split.withEmojiFixtureDir(null).jukeboxPort());

        MediaGatewayMain.ServerConfig legacy = canonical(0, root, -1, true, false);
        assertTrue(legacy.withPoolSizes(4, 32, 4, 32).allowLegacySharedJukeboxForTestOnly());
        assertEquals(-1, legacy.withPoolSizes(4, 32, 4, 32).jukeboxPort());
        // withSplitJukebox atomically clears legacy so root/port never sit in a conflict state.
        MediaGatewayMain.ServerConfig switched = legacy.withSplitJukebox(root, 0);
        assertFalse(switched.allowLegacySharedJukeboxForTestOnly());
        assertEquals(0, switched.jukeboxPort());

        // The 22-arg compatibility constructor still delegates with the disabled pair.
        MediaGatewayMain.ServerConfig compat =
                new MediaGatewayMain.ServerConfig(
                        0,
                        SECRET,
                        DEPLOYMENT,
                        120L,
                        3600L,
                        1024,
                        1_000_000L,
                        100_000L,
                        false,
                        tmp.resolve("p"),
                        tmp.resolve("a"),
                        null,
                        null,
                        false,
                        8,
                        128,
                        24,
                        64,
                        24,
                        64,
                        30_000L,
                        null);
        assertEquals(-1, compat.jukeboxPort());
        assertFalse(compat.allowLegacySharedJukeboxForTestOnly());

        // The previous 23-arg canonical signature (with blocksRoot) also delegates disabled.
        MediaGatewayMain.ServerConfig compat23 =
                new MediaGatewayMain.ServerConfig(
                        0,
                        SECRET,
                        DEPLOYMENT,
                        120L,
                        3600L,
                        1024,
                        1_000_000L,
                        100_000L,
                        false,
                        tmp.resolve("p"),
                        tmp.resolve("a"),
                        null,
                        null,
                        false,
                        8,
                        128,
                        24,
                        64,
                        24,
                        64,
                        30_000L,
                        null,
                        tmp.resolve("blocks"));
        assertEquals(-1, compat23.jukeboxPort());
        assertFalse(compat23.allowLegacySharedJukeboxForTestOnly());
        assertEquals(tmp.resolve("blocks"), compat23.blocksRoot());
    }

    private static void assertCli(
            String expectedCode,
            boolean requireProduction,
            boolean production,
            boolean portProvided,
            int jukeboxPort,
            boolean rootPresent,
            boolean legacyFlag) {
        var refusal =
                MediaGatewayMain.jukeboxCliRefusal(
                        requireProduction,
                        production,
                        portProvided,
                        jukeboxPort,
                        8787,
                        rootPresent,
                        legacyFlag);
        if (expectedCode == null) {
            assertTrue(refusal.isEmpty(), "expected startup to proceed, got " + refusal);
        } else {
            assertEquals(expectedCode, refusal.orElseThrow());
        }
    }

    @Test
    void cliDecisionTableAllTenRowsInPriorityOrder() {
        // FUGU_REQUIRE_PRODUCTION activates only on the exact value "1".
        assertTrue(MediaGatewayMain.requireProductionRequested("1"));
        assertFalse(MediaGatewayMain.requireProductionRequested("true"));
        assertFalse(MediaGatewayMain.requireProductionRequested("01"));
        assertFalse(MediaGatewayMain.requireProductionRequested(" 1"));
        assertFalse(MediaGatewayMain.requireProductionRequested(""));
        assertFalse(MediaGatewayMain.requireProductionRequested(null));

        // Row 1 (wins over every lower row, including invalid ports and the legacy flag).
        assertCli("PRODUCTION_MODE_REQUIRED", true, false, false, -1, false, false);
        assertCli("PRODUCTION_MODE_REQUIRED", true, false, true, 0, true, true);
        assertCli("PRODUCTION_MODE_REQUIRED", true, false, true, 8786, true, false);
        // Row 2 (wins over Row 3).
        assertCli("LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCTION", false, true, false, -1, true, true);
        assertCli("LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCTION", false, true, true, 0, true, true);
        // Row 3: explicit 0 / -1 are provided=true, strictly unlike the unset -1 sentinel.
        assertCli("INVALID_JUKEBOX_PORT", false, false, true, 0, true, false);
        assertCli("INVALID_JUKEBOX_PORT", false, false, true, -1, true, false);
        assertCli("INVALID_JUKEBOX_PORT", false, true, true, 65536, false, false);
        assertCli("INVALID_JUKEBOX_PORT", false, false, true, 8787, true, false);
        assertCli("INVALID_JUKEBOX_PORT", false, false, true, 0, true, true);
        // Row 4.
        assertCli("LEGACY_AND_SPLIT_CONFLICT", false, false, true, 8786, true, true);
        assertCli("LEGACY_AND_SPLIT_CONFLICT", false, false, true, 8786, false, true);
        // Row 5.
        assertCli("JUKEBOX_ROOT_REQUIRED", false, false, true, 8786, false, false);
        assertCli("JUKEBOX_ROOT_REQUIRED", false, true, true, 8786, false, false);
        // Row 6.
        assertCli("LEGACY_JUKEBOX_ROOT_REQUIRED", false, false, false, -1, false, true);
        // Row 7.
        assertCli("JUKEBOX_SPLIT_PORT_REQUIRED", false, false, false, -1, true, false);
        assertCli("JUKEBOX_SPLIT_PORT_REQUIRED", false, true, false, -1, true, false);
        // Row 8: default-closed start (with or without --production once Row 1 does not apply).
        assertCli(null, false, false, false, -1, false, false);
        assertCli(null, false, true, false, -1, false, false);
        assertCli(null, true, true, false, -1, false, false);
        // Row 9: split start.
        assertCli(null, false, false, true, 8786, true, false);
        assertCli(null, false, true, true, 8786, true, false);
        // Row 10: the product CLI has no legacy mode and must refuse without transitioning.
        assertCli(
                "LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCT_CLI", false, false, false, -1, true, true);
    }

    private Path jukeboxRootWithMedia() throws Exception {
        Path root = tmp.resolve("jukebox-live");
        Files.createDirectories(root.resolve("audio"));
        Files.createDirectories(root.resolve("covers"));
        Files.write(
                root.resolve("audio").resolve(HASH + ".ogg"),
                "0123456789abcdef".getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("covers").resolve(HASH + ".png"), InspectService.tinyPng());
        return root;
    }

    private static String token(String kind) {
        return JukeboxReadToken.issue(
                SECRET,
                DEPLOYMENT,
                SUB,
                HASH,
                kind,
                Instant.now().getEpochSecond() + 300);
    }

    private static HttpResponse<String> getString(HttpClient client, String url, String bearer)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).GET();
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void disabledMainListenerAlwaysIsolatesJukeboxPaths() throws Exception {
        MediaGatewayMain.ServerConfig cfg =
                MediaGatewayMain.ServerConfig.defaults(
                        0, SECRET, DEPLOYMENT, tmp.resolve("assets"), tmp.resolve("packs"), null);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(cfg)) {
            HttpClient client = newClient();
            HttpResponse<String> health = getString(client, server.baseUrl() + "/health", null);
            assertEquals(200, health.statusCode());
            assertTrue(health.body().contains("\"jukebox\":false"));
            assertTrue(health.body().contains("\"jukeboxMode\":\"disabled\""));
            assertFalse(server.jukeboxEnabled());
            assertEquals(-1, server.jukeboxPort());
            assertNull(server.jukeboxBaseUrl());

            for (String path :
                    new String[] {
                        "/v1/jukebox",
                        "/v1/jukebox/",
                        "/v1/jukebox/audio/" + HASH,
                        "/v1/jukebox/cover/" + HASH
                    }) {
                HttpResponse<String> rsp =
                        getString(client, server.baseUrl() + path, token("audio"));
                assertEquals(404, rsp.statusCode(), path);
                assertTrue(rsp.body().contains("JUKEBOX_PATH_ISOLATED"), path + " -> " + rsp.body());
            }
            HttpResponse<String> post =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.baseUrl() + "/v1/jukebox/audio/" + HASH))
                                    .header("Authorization", "Bearer " + token("audio"))
                                    .POST(HttpRequest.BodyPublishers.noBody())
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(404, post.statusCode());
            assertTrue(post.body().contains("JUKEBOX_PATH_ISOLATED"));

            // General main-listener routes are unaffected by the isolation.
            HttpResponse<String> minted =
                    client.send(
                            HttpRequest.newBuilder(URI.create(server.baseUrl() + "/v1/token"))
                                    .header("X-Fugu-Media-Secret", SECRET)
                                    .header("Content-Type", "application/json")
                                    .POST(
                                            HttpRequest.BodyPublishers.ofString(
                                                    "{\"sub\":\"" + SUB + "\"}"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(200, minted.statusCode());
        }
    }

    @Test
    void splitDedicatedListenerServesOnlyMediaRoutes() throws Exception {
        Path root = jukeboxRootWithMedia();
        MediaGatewayMain.ServerConfig cfg =
                MediaGatewayMain.ServerConfig.defaults(
                                0,
                                SECRET,
                                DEPLOYMENT,
                                tmp.resolve("assets"),
                                tmp.resolve("packs"),
                                null)
                        .withSplitJukebox(root, 0);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(cfg)) {
            HttpClient client = newClient();
            assertTrue(server.jukeboxEnabled());
            assertEquals("split-loopback", server.jukeboxMode());
            assertTrue(server.jukeboxPort() > 0);
            assertTrue(server.jukeboxPort() != server.port());
            assertNotNull(server.jukeboxBaseUrl());
            assertTrue(server.jukeboxBaseUrl().startsWith("http://127.0.0.1:"));
            assertEquals(
                    "http://127.0.0.1:" + server.jukeboxPort(), server.jukeboxBaseUrl());
            // Actual bind address of the dedicated listener (P2-4): loopback only.
            assertNotNull(server.jukeboxAddress());
            assertTrue(server.jukeboxAddress().getAddress().isLoopbackAddress());
            assertEquals("127.0.0.1", server.jukeboxAddress().getAddress().getHostAddress());
            assertEquals(server.jukeboxPort(), server.jukeboxAddress().getPort());

            HttpResponse<String> health = getString(client, server.baseUrl() + "/health", null);
            assertTrue(health.body().contains("\"jukebox\":true"));
            assertTrue(health.body().contains("\"jukeboxMode\":\"split-loopback\""));

            // Main listener: always isolated, even with a valid media token.
            for (String path :
                    new String[] {"/v1/jukebox", "/v1/jukebox/audio/" + HASH}) {
                HttpResponse<String> rsp =
                        getString(client, server.baseUrl() + path, token("audio"));
                assertEquals(404, rsp.statusCode(), path);
                assertTrue(rsp.body().contains("JUKEBOX_PATH_ISOLATED"), path);
            }

            String dedicated = server.jukeboxBaseUrl();
            HttpResponse<byte[]> audio =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(dedicated + "/v1/jukebox/audio/" + HASH))
                                    .header("Authorization", "Bearer " + token("audio"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, audio.statusCode());
            assertEquals("audio/ogg", audio.headers().firstValue("Content-Type").orElse(""));

            HttpResponse<byte[]> cover =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(dedicated + "/v1/jukebox/cover/" + HASH))
                                    .header("Authorization", "Bearer " + token("cover"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, cover.statusCode());
            assertEquals("image/png", cover.headers().firstValue("Content-Type").orElse(""));

            HttpResponse<String> noToken =
                    getString(client, dedicated + "/v1/jukebox/audio/" + HASH, null);
            assertEquals(401, noToken.statusCode());
            assertTrue(noToken.body().contains("NO_TOKEN"));

            HttpResponse<String> badHash =
                    getString(client, dedicated + "/v1/jukebox/audio/_probe", token("audio"));
            assertEquals(400, badHash.statusCode());
            assertTrue(badHash.body().contains("BAD_HASH"));

            // Every non-media path on the dedicated listener is 404.
            for (String path :
                    new String[] {
                        "/v1/jukebox",
                        "/v1/jukebox/",
                        "/health",
                        "/v1/token",
                        "/v1/assets/some-id",
                        "/packs/FuguSoundboardPack.zip"
                    }) {
                HttpResponse<String> rsp = getString(client, dedicated + path, token("audio"));
                assertEquals(404, rsp.statusCode(), path);
            }
            HttpResponse<String> postDedicated =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    dedicated + "/v1/jukebox/audio/" + HASH))
                                    .header("Authorization", "Bearer " + token("audio"))
                                    .POST(HttpRequest.BodyPublishers.noBody())
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(405, postDedicated.statusCode());
        }
    }

    @Test
    void legacyFlagIsRefusedFailClosedByProductServer() throws Exception {
        // P1-1 regression: the product JAR ships no co-located legacy handler. A config
        // carrying allowLegacySharedJukeboxForTestOnly=true (valid as a config object per
        // the layer-2 predicates) must be refused by startServer before anything binds,
        // so audio can never be served from the main listener through a legacy mode.
        Path root = jukeboxRootWithMedia();
        MediaGatewayMain.ServerConfig cfg = canonical(0, root, -1, true, false);
        assertRefusal(
                () -> MediaGatewayMain.startServer(cfg), "LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCT");
        // Also with a custom handler: legacy refusal wins over the split-only mount rule.
        assertRefusal(
                () ->
                        MediaGatewayMain.startServer(
                                cfg, new JukeboxMediaHandler(root, SECRET, DEPLOYMENT)),
                "LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCT");

        // The main listener of a product (disabled) server still isolates every jukebox
        // path, including with a valid media token.
        MediaGatewayMain.ServerConfig disabled =
                MediaGatewayMain.ServerConfig.defaults(
                        0, SECRET, DEPLOYMENT, tmp.resolve("assets"), tmp.resolve("packs"), null);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(disabled)) {
            HttpResponse<String> audio =
                    getString(
                            newClient(),
                            server.baseUrl() + "/v1/jukebox/audio/" + HASH,
                            token("audio"));
            assertEquals(404, audio.statusCode());
            assertTrue(audio.body().contains("JUKEBOX_PATH_ISOLATED"));
            HttpResponse<String> health =
                    getString(newClient(), server.baseUrl() + "/health", null);
            assertTrue(health.body().contains("\"jukeboxMode\":\"disabled\""));
            assertFalse(health.body().contains("legacy"));
        }
    }

    @Test
    void customHandlerIsMountedOnlyOnDedicatedListener() throws Exception {
        Path root = jukeboxRootWithMedia();
        JukeboxMediaHandler custom = new JukeboxMediaHandler(root, SECRET, DEPLOYMENT);
        MediaGatewayMain.ServerConfig cfg =
                MediaGatewayMain.ServerConfig.defaults(
                                0,
                                SECRET,
                                DEPLOYMENT,
                                tmp.resolve("assets"),
                                tmp.resolve("packs"),
                                null)
                        .withSplitJukebox(root, 0);
        try (MediaGatewayMain.RunningServer server =
                MediaGatewayMain.startServer(cfg, custom)) {
            assertTrue(server.jukeboxHandler() == custom);
            HttpClient client = newClient();
            HttpResponse<String> mainRsp =
                    getString(client, server.baseUrl() + "/v1/jukebox/audio/" + HASH, token("audio"));
            assertEquals(404, mainRsp.statusCode());
            assertTrue(mainRsp.body().contains("JUKEBOX_PATH_ISOLATED"));

            HttpResponse<byte[]> dedicatedRsp =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    server.jukeboxBaseUrl()
                                                            + "/v1/jukebox/audio/"
                                                            + HASH))
                                    .header("Authorization", "Bearer " + token("audio"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, dedicatedRsp.statusCode());
        }
        // A custom handler without a split listener is refused rather than mounted on main.
        assertRefusal(
                () ->
                        MediaGatewayMain.startServer(
                                MediaGatewayMain.ServerConfig.defaults(
                                        0,
                                        SECRET,
                                        DEPLOYMENT,
                                        tmp.resolve("a2"),
                                        tmp.resolve("p2"),
                                        null),
                                custom),
                "CUSTOM_JUKEBOX_HANDLER_REQUIRES_SPLIT_JUKEBOX");
    }

    private static Inet4Address pickNonLoopbackIpv4() throws Exception {
        Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
        while (ifaces.hasMoreElements()) {
            NetworkInterface iface = ifaces.nextElement();
            if (!iface.isUp() || iface.isLoopback()) {
                continue;
            }
            Enumeration<InetAddress> addrs = iface.getInetAddresses();
            while (addrs.hasMoreElements()) {
                InetAddress addr = addrs.nextElement();
                if (addr instanceof Inet4Address v4
                        && !v4.isLoopbackAddress()
                        && !v4.isAnyLocalAddress()) {
                    return v4;
                }
            }
        }
        return null;
    }

    @Test
    void dedicatedListenerBindsLoopbackOnly() throws Exception {
        Path root = jukeboxRootWithMedia();
        MediaGatewayMain.ServerConfig cfg =
                MediaGatewayMain.ServerConfig.defaults(
                                0,
                                SECRET,
                                DEPLOYMENT,
                                tmp.resolve("assets"),
                                tmp.resolve("packs"),
                                null)
                        .withSplitJukebox(root, 0);
        try (MediaGatewayMain.RunningServer server = MediaGatewayMain.startServer(cfg)) {
            // Actual bind address (HttpServer.getAddress() route) must be loopback.
            assertNotNull(server.jukeboxAddress());
            InetAddress bound = server.jukeboxAddress().getAddress();
            assertTrue(bound.isLoopbackAddress(), "dedicated listener bound to " + bound);
            assertEquals("127.0.0.1", bound.getHostAddress());
            assertEquals(server.jukeboxPort(), server.jukeboxAddress().getPort());
            assertEquals("http://127.0.0.1:" + server.jukeboxPort(), server.jukeboxBaseUrl());

            // When a non-loopback IPv4 exists, connecting to it on the dedicated port
            // must be refused (the listener is not reachable off-loopback).
            Inet4Address external = pickNonLoopbackIpv4();
            if (external != null) {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(external, server.jukeboxPort()), 1500);
                    fail("dedicated listener accepted a non-loopback connection to " + external);
                } catch (IOException expected) {
                    // Connection refused/reset: not reachable via the external address.
                }
            }
        }
    }

    private MediaGatewayMain.RunningServer startPackServer(Path packDir) throws Exception {
        MediaGatewayMain.ServerConfig cfg =
                MediaGatewayMain.ServerConfig.defaults(
                        0, SECRET, DEPLOYMENT, tmp.resolve("assets-" + packDir.getFileName()), packDir, null);
        return MediaGatewayMain.startServer(cfg);
    }

    @Test
    void packAdmissionProbeGateIsIndependentOfStreamBudget() {
        AtomicLong now = new AtomicLong(1_700_000_000_000L);
        MediaGatewayMain.PackAdmission admission =
                new MediaGatewayMain.PackAdmission(10, 10_000L, 2, 8, now::get, 3, 10_000L);
        assertTrue(admission.tryProbe("203.0.113.1"));
        assertTrue(admission.tryProbe("203.0.113.1"));
        assertTrue(admission.tryProbe("203.0.113.1"));
        assertFalse(admission.tryProbe("203.0.113.1"));
        // Stream budget is untouched by probe exhaustion, and a second client is unaffected.
        assertEquals(
                MediaGatewayMain.PackAdmission.Decision.ALLOWED,
                admission.tryAcquire("203.0.113.1"));
        admission.release("203.0.113.1");
        assertTrue(admission.tryProbe("203.0.113.2"));
        // After the probe window the same client may probe again.
        now.addAndGet(10_001L);
        assertTrue(admission.tryProbe("203.0.113.1"));
    }

    @Test
    void missingPackProbesDoNotConsumeStreamBudget() throws Exception {
        Path packDir = Files.createDirectories(tmp.resolve("packs-probe1"));
        byte[] zipBytes = {'P', 'K', 3, 4, 1, 2, 3, 4};
        Files.write(packDir.resolve("sample.zip"), zipBytes);
        try (MediaGatewayMain.RunningServer server = startPackServer(packDir)) {
            HttpClient client = newClient();
            for (int i = 0; i < 30; i++) {
                HttpResponse<String> missing =
                        getString(client, server.baseUrl() + "/packs/missing.zip", null);
                assertEquals(404, missing.statusCode(), "probe #" + i);
            }
            // 30 misses far exceed the stream budget (10/10s) yet the valid pack still serves.
            HttpResponse<byte[]> valid =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(server.baseUrl() + "/packs/sample.zip"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, valid.statusCode());
            assertArrayEquals(zipBytes, valid.body());
        }
    }

    @Test
    void missingPackProbeBudgetExhaustionStillServesValidPacks() throws Exception {
        Path packDir = Files.createDirectories(tmp.resolve("packs-probe2"));
        byte[] zipBytes = {'P', 'K', 3, 4, 5, 6, 7, 8};
        Files.write(packDir.resolve("sample.zip"), zipBytes);
        try (MediaGatewayMain.RunningServer server = startPackServer(packDir)) {
            HttpClient client = newClient();
            boolean sawRateLimit = false;
            int attempts = MediaGatewayMain.PACK_PROBE_MAX_PER_WINDOW + 30;
            for (int i = 0; i < attempts && !sawRateLimit; i++) {
                HttpResponse<String> missing =
                        getString(client, server.baseUrl() + "/packs/missing.zip", null);
                if (missing.statusCode() == 429) {
                    sawRateLimit = true;
                    assertTrue(missing.body().contains("RATE_LIMIT"), missing.body());
                } else {
                    assertEquals(404, missing.statusCode(), "probe #" + i);
                }
            }
            assertTrue(sawRateLimit, "missing-pack probe budget was never exhausted");
            // The probe budget is separate: an existing pack is still served (200).
            HttpResponse<byte[]> valid =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(server.baseUrl() + "/packs/sample.zip"))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, valid.statusCode());
            assertArrayEquals(zipBytes, valid.body());
        }
    }

    @Test
    void existingPackStreamDenialDoesNotOpenChannel() throws Exception {
        Path packDir = Files.createDirectories(tmp.resolve("packs-deny"));
        byte[] zipBytes = {'P', 'K', 3, 4, 9, 10, 11, 12};
        Files.write(packDir.resolve("sample.zip"), zipBytes);
        try (MediaGatewayMain.RunningServer server = startPackServer(packDir)) {
            // The before-stream hook runs only after the pack channel has been opened,
            // so its entry count proves whether a request reached the open/stream path.
            AtomicInteger hookEntries = new AtomicInteger();
            CountDownLatch twoEntered = new CountDownLatch(2);
            CountDownLatch release = new CountDownLatch(1);
            server.packAdmission()
                    .setBeforeStreamHook(
                            () -> {
                                hookEntries.incrementAndGet();
                                twoEntered.countDown();
                                try {
                                    release.await(10, TimeUnit.SECONDS);
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                }
                            });
            HttpClient client = newClient();
            ExecutorService callers = Executors.newFixedThreadPool(2);
            try {
                List<Future<HttpResponse<byte[]>>> inFlight =
                        new java.util.ArrayList<>();
                for (int i = 0; i < 2; i++) {
                    inFlight.add(
                            callers.submit(
                                    () ->
                                            client.send(
                                                    HttpRequest.newBuilder(
                                                                    URI.create(
                                                                            server.baseUrl()
                                                                                    + "/packs/sample.zip"))
                                                            .GET()
                                                            .build(),
                                                    HttpResponse.BodyHandlers.ofByteArray())));
                }
                assertTrue(
                        twoEntered.await(5, TimeUnit.SECONDS), "held streams did not enter hook");
                assertEquals(2, hookEntries.get());

                // Per-client active cap (2) is held: the next existing-pack request is
                // denied by stream admission before any channel open (hook stays at 2).
                HttpResponse<String> denied =
                        getString(client, server.baseUrl() + "/packs/sample.zip", null);
                assertEquals(429, denied.statusCode());
                assertEquals(2, hookEntries.get(), "denied request must not open the pack channel");

                release.countDown();
                for (Future<HttpResponse<byte[]>> f : inFlight) {
                    assertEquals(200, f.get(5, TimeUnit.SECONDS).statusCode());
                }
                assertEquals(0, server.packAdmission().activeGlobal());
            } finally {
                release.countDown();
                callers.shutdownNow();
                server.packAdmission().setBeforeStreamHook(null);
            }
        }
    }
}
