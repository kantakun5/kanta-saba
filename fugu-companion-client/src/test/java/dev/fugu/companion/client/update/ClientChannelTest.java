package dev.fugu.companion.client.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ClientChannelTest {
    @Test
    void newerPatchIsDetected() {
        assertTrue(ClientChannel.isNewer("1.0.1", "1.0.0"));
        assertTrue(ClientChannel.isNewer("1.1.0", "1.0.9"));
        assertFalse(ClientChannel.isNewer("1.0.0", "1.0.0"));
        assertFalse(ClientChannel.isNewer("1.0.0", "1.0.1"));
    }

    @Test
    void missingLocalCountsAsZero() {
        assertTrue(ClientChannel.isNewer("1.0.0", null));
        assertTrue(ClientChannel.isNewer("1.0.0", ""));
        assertEquals(1, ClientChannel.compareSemver("1.0.0", "0.0.0"));
    }

    @Test
    void parsesLatestJson() {
        String json =
                """
                {
                  "installerVersion": "1.2.3",
                  "downloadUrl": "https://www.knt5.com/downloads/FuguClientInstaller-1.2.3.zip",
                  "pageUrl": "https://www.knt5.com/#install",
                  "notes": "HUD fix"
                }
                """;
        var snap = ClientChannel.parse(json).orElseThrow();
        assertEquals("1.2.3", snap.installerVersion());
        assertEquals("https://www.knt5.com/#install", snap.pageUrl());
        assertEquals("HUD fix", snap.notes());
    }
}
