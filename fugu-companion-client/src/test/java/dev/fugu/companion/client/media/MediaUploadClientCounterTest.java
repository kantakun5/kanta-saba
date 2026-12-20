package dev.fugu.companion.client.media;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * B-296 L4: construction counter for {@link MediaUploadClient}. Construction
 * alone must not connect, so the loopback discard port is never dialed.
 * L5 relies on {@code createdCountForTest() == 0} for no-construction paths.
 */
class MediaUploadClientCounterTest {
    @Test
    void counterTracksConstructionsAndResets() {
        MediaUploadClient.resetCreatedCountForTest();
        assertEquals(0L, MediaUploadClient.createdCountForTest());

        // No connection is made by the constructor.
        new MediaUploadClient("http://127.0.0.1:1", 10, 10);
        new MediaUploadClient("http://127.0.0.1:1", 10, 10);
        assertEquals(2L, MediaUploadClient.createdCountForTest());

        // The 1-arg constructor delegates to the 3-arg one: counted exactly once.
        new MediaUploadClient("http://127.0.0.1:1");
        assertEquals(3L, MediaUploadClient.createdCountForTest());

        MediaUploadClient.resetCreatedCountForTest();
        assertEquals(0L, MediaUploadClient.createdCountForTest());
    }
}
