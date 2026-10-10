package dev.fugu.companion.client.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class MediaUploadClientTest {
    @Test
    void extractsAssetId() {
        assertEquals(
                "abc-123",
                MediaUploadClient.extract("{\"ok\":true,\"assetId\":\"abc-123\"}", "assetId"));
    }

    @Test
    void missing() {
        assertNull(MediaUploadClient.extract("{\"ok\":false}", "assetId"));
    }
}
