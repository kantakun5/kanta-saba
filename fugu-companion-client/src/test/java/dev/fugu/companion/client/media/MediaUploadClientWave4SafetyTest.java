package dev.fugu.companion.client.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for W4-E fugu-companion-client fixes (BUG-128, BUG-131). */
final class MediaUploadClientWave4SafetyTest {
    @Test
    void bug131UploadRejectsOversizedLocalFileBeforeHttp(@TempDir Path dir) throws Exception {
        Path big = dir.resolve("huge.png");
        Files.write(big, new byte[MediaUploadClient.MAX_UPLOAD_BYTES + 1]);
        // Unreachable port proves HTTP was never even attempted.
        MediaUploadClient client = new MediaUploadClient("http://127.0.0.1:1");
        MediaUploadClient.UploadResult res = client.upload("tok", big, "image/png");
        assertFalse(res.ok());
        assertEquals("OVERSIZED", res.code());
    }

    @Test
    void bug128UploadAndMetaRejectOversizedResponsesWithoutOom() throws Exception {
        byte[] huge = new byte[MediaUploadClient.MAX_RESPONSE_BYTES + 1024];
        Arrays.fill(huge, (byte) 'a');
        HttpServer stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext(
                "/v1/upload",
                ex -> {
                    ex.sendResponseHeaders(200, huge.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(huge);
                    }
                });
        stub.createContext(
                "/v1/assets/a1/meta",
                ex -> {
                    ex.sendResponseHeaders(200, huge.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(huge);
                    }
                });
        stub.start();
        try {
            MediaUploadClient client =
                    new MediaUploadClient("http://127.0.0.1:" + stub.getAddress().getPort());
            var up = client.uploadBytes("tok", new byte[] {1, 2}, "image/png");
            assertFalse(up.ok());
            assertEquals("RESPONSE_TOO_LARGE", up.code());
            assertTrue(client.fetchAssetMeta("a1").isEmpty());
        } finally {
            stub.stop(0);
        }
    }
}
