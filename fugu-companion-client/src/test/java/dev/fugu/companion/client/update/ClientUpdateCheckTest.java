package dev.fugu.companion.client.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ClientUpdateCheckTest {
    @Test
    void manualJarUserOnCurrentVersionDoesNotTriggerFalsePositive() {
        String json =
                """
                {
                  "installerVersion": "1.0.6",
                  "companionFilename": "FuguCompanion-0.1.7-S9.jar",
                  "pageUrl": "https://www.knt5.com/#install",
                  "notes": "B-134"
                }
                """;
        ClientChannel.Snapshot snap = ClientChannel.parse(json).orElseThrow();
        assertEquals("0.1.7-S9", snap.companionVersion());
        assertTrue(ClientChannel.evaluateUpdate(snap, null, "0.1.7-S9").isEmpty());
    }

    @Test
    void manualJarUserDetectsNewerCompanionVersion() {
        String json =
                """
                {
                  "installerVersion": "1.0.7",
                  "companionFilename": "FuguCompanion-0.1.8-S9.jar",
                  "pageUrl": "https://www.knt5.com/#install",
                  "notes": "New update"
                }
                """;
        ClientChannel.Snapshot snap = ClientChannel.parse(json).orElseThrow();
        var info = ClientChannel.evaluateUpdate(snap, "", "0.1.7-S9").orElseThrow();
        assertEquals("0.1.7-S9", info.localVersion());
        assertEquals("0.1.8-S9", info.remoteVersion());
        assertEquals("https://www.knt5.com/#install", info.pageUrl());
    }

    @Test
    void installerUserStillComparesInstallerVersion() {
        String json =
                """
                {
                  "installerVersion": "1.0.7",
                  "companionFilename": "FuguCompanion-0.1.7-S9.jar",
                  "pageUrl": "https://www.knt5.com/#install",
                  "notes": "Installer fix"
                }
                """;
        ClientChannel.Snapshot snap = ClientChannel.parse(json).orElseThrow();
        var info = ClientChannel.evaluateUpdate(snap, "1.0.6", "0.1.7-S9").orElseThrow();
        assertEquals("1.0.6", info.localVersion());
        assertEquals("1.0.7", info.remoteVersion());
    }

    @Test
    void numericSuffixComparisonDetectsS9ToS10Update() {
        assertTrue(ClientChannel.isNewer("0.1.7-S10", "0.1.7-S9"));
        assertTrue(ClientChannel.compareSemver("0.1.7-S10", "0.1.7-S9") > 0);
        assertTrue(ClientChannel.compareSemver("0.1.7-S9", "0.1.7-S10") < 0);

        String jsonS10 =
                """
                {
                  "installerVersion": "1.0.7",
                  "companionFilename": "FuguCompanion-0.1.7-S10.jar",
                  "pageUrl": "https://www.knt5.com/#install",
                  "notes": "S10 update"
                }
                """;
        ClientChannel.Snapshot snapS10 = ClientChannel.parse(jsonS10).orElseThrow();
        var info = ClientChannel.evaluateUpdate(snapS10, null, "0.1.7-S9").orElseThrow();
        assertEquals("0.1.7-S9", info.localVersion());
        assertEquals("0.1.7-S10", info.remoteVersion());

        String jsonS9 =
                """
                {
                  "installerVersion": "1.0.6",
                  "companionFilename": "FuguCompanion-0.1.7-S9.jar",
                  "pageUrl": "https://www.knt5.com/#install",
                  "notes": "S9"
                }
                """;
        ClientChannel.Snapshot snapS9 = ClientChannel.parse(jsonS9).orElseThrow();
        assertTrue(ClientChannel.evaluateUpdate(snapS9, null, "0.1.7-S10").isEmpty());
    }
}
