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

    @Test
    void parsesCompanionAndFabricFields() {
        String json =
                """
                {
                  "installerVersion": "1.0.7",
                  "downloadUrl": "https://www.knt5.com/downloads/FuguClientInstaller-1.0.7.zip",
                  "pageUrl": "https://www.knt5.com/#install",
                  "notes": "n",
                  "companionVersion": "0.1.8-S9",
                  "companionFilename": "FuguCompanion-0.1.8-S9.jar",
                  "companionUrl": "https://www.knt5.com/downloads/FuguCompanion-0.1.8-S9.jar",
                  "companionPath": "downloads/FuguCompanion-0.1.8-S9.jar",
                  "companionSha256": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                  "companionSizeBytes": 1234567,
                  "fabricApiVersion": "0.156.0+26.2",
                  "fabricApiFilename": "fabric-api-0.156.0+26.2.jar",
                  "fabricApiUrl": "https://www.knt5.com/downloads/fabric-api-0.156.0+26.2.jar",
                  "fabricApiPath": "downloads/fabric-api-0.156.0+26.2.jar",
                  "fabricApiSha256": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                  "fabricApiSizeBytes": "7654321"
                }
                """;
        var snap = ClientChannel.parse(json).orElseThrow();
        assertEquals("0.1.8-S9", snap.companionVersion());
        assertEquals("FuguCompanion-0.1.8-S9.jar", snap.companionFilename());
        assertEquals(
                "https://www.knt5.com/downloads/FuguCompanion-0.1.8-S9.jar", snap.companionUrl());
        assertEquals("downloads/FuguCompanion-0.1.8-S9.jar", snap.companionPath());
        assertEquals("a".repeat(64), snap.companionSha256());
        assertEquals(1234567L, snap.companionSizeBytes());
        assertEquals("0.156.0+26.2", snap.fabricApiVersion());
        assertEquals("fabric-api-0.156.0+26.2.jar", snap.fabricApiFilename());
        assertEquals(
                "https://www.knt5.com/downloads/fabric-api-0.156.0+26.2.jar", snap.fabricApiUrl());
        assertEquals("downloads/fabric-api-0.156.0+26.2.jar", snap.fabricApiPath());
        assertEquals("b".repeat(64), snap.fabricApiSha256());
        assertEquals(7654321L, snap.fabricApiSizeBytes());
    }

    @Test
    void oldManifestWithoutCompanionFieldsStaysParseable() {
        String json =
                """
                {"installerVersion":"1.0.5","downloadPath":"/downloads/x.zip","pageUrl":"https://www.knt5.com/#install"}
                """;
        var snap = ClientChannel.parse(json).orElseThrow();
        assertEquals("1.0.5", snap.installerVersion());
        assertEquals("https://www.knt5.com/downloads/x.zip", snap.downloadUrl());
        assertEquals("", snap.companionVersion());
        assertEquals("", snap.companionFilename());
        assertEquals("", snap.companionUrl());
        assertEquals("", snap.companionSha256());
        assertEquals(0L, snap.companionSizeBytes());
        assertEquals("", snap.fabricApiVersion());
        assertEquals(0L, snap.fabricApiSizeBytes());
    }

    @Test
    void downloadPathFallbackBuildsUrlWhenDownloadUrlMissing() {
        String json =
                """
                {"installerVersion":"1.0.6","downloadPath":"downloads/y.zip"}
                """;
        var snap = ClientChannel.parse(json).orElseThrow();
        assertEquals("https://www.knt5.com/downloads/y.zip", snap.downloadUrl());
        assertEquals(ClientChannel.DEFAULT_PAGE_URL, snap.pageUrl());
    }

    @Test
    void companionUrlFallsBackToCompanionPath() {
        String json =
                """
                {"installerVersion":"1.0.7","companionPath":"/downloads/FuguCompanion-0.1.7-S9.jar","fabricApiPath":"downloads/fabric-api.jar"}
                """;
        var snap = ClientChannel.parse(json).orElseThrow();
        assertEquals(
                "https://www.knt5.com/downloads/FuguCompanion-0.1.7-S9.jar", snap.companionUrl());
        assertEquals("https://www.knt5.com/downloads/fabric-api.jar", snap.fabricApiUrl());
    }

    @Test
    void legacyFourArgConstructorNormalizesNulls() {
        var snap = new ClientChannel.Snapshot("1.0.0", null, null, null);
        assertEquals("1.0.0", snap.installerVersion());
        assertEquals("", snap.downloadUrl());
        assertEquals("", snap.pageUrl());
        assertEquals("", snap.notes());
        assertEquals("", snap.companionVersion());
        assertEquals(0L, snap.companionSizeBytes());
    }
}
