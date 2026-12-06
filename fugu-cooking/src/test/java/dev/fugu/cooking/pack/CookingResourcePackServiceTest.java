package dev.fugu.cooking.pack;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import dev.fugu.cooking.core.CookingConfig;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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

        // Occupy a known port on a custom serverport? Wait: pick a port and occupy it
        // First test explicit port? No, occupy 8371 (if free) or test normal bind + busy fallback.
        // To avoid host port flakiness, start first service on auto port (serverPort=1125 -> 8371 or ephemeral),
        // then start a second service targeting the same resolved port!
        CookingConfig cfg = CookingConfig.defaults();
        try (CookingResourcePackService first = new CookingResourcePackService(cfg, temp, 1125, null)) {
            first.start();
            assertTrue(first.enabled());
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
}
