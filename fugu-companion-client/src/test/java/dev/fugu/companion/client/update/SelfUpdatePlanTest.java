package dev.fugu.companion.client.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class SelfUpdatePlanTest {
    private static final String SHA_A = "a".repeat(64);
    private static final String SHA_B = "b".repeat(64);

    private static ClientChannel.Snapshot base() {
        return new ClientChannel.Snapshot(
                "1.0.7",
                "https://www.knt5.com/downloads/FuguClientInstaller-1.0.7.zip",
                "https://www.knt5.com/#install",
                "",
                "0.1.7-S9",
                "FuguCompanion-0.1.7-S9.jar",
                "https://www.knt5.com/downloads/FuguCompanion-0.1.7-S9.jar",
                "downloads/FuguCompanion-0.1.7-S9.jar",
                SHA_A,
                5_000_000L,
                "0.156.0+26.2",
                "fabric-api-0.156.0+26.2.jar",
                "https://www.knt5.com/downloads/fabric-api-0.156.0+26.2.jar",
                "downloads/fabric-api-0.156.0+26.2.jar",
                SHA_B,
                2_000_000L);
    }

    private static ClientChannel.Snapshot withCompanion(
            String filename, String url, String sha, long size) {
        ClientChannel.Snapshot b = base();
        return new ClientChannel.Snapshot(
                b.installerVersion(),
                b.downloadUrl(),
                b.pageUrl(),
                b.notes(),
                b.companionVersion(),
                filename,
                url,
                b.companionPath(),
                sha,
                size,
                b.fabricApiVersion(),
                b.fabricApiFilename(),
                b.fabricApiUrl(),
                b.fabricApiPath(),
                b.fabricApiSha256(),
                b.fabricApiSizeBytes());
    }

    @Test
    void validNewerCompanionCreatesPlanWithOptionalFabricApi() {
        var plan = SelfUpdatePlan.create(base(), "0.1.6-S9").orElseThrow();
        assertEquals("0.1.6-S9", plan.currentVersion());
        assertEquals("0.1.7-S9", plan.targetVersion());
        assertEquals("FuguCompanion-0.1.7-S9.jar", plan.companion().filename());
        assertEquals(SHA_A, plan.companion().sha256());
        assertTrue(plan.fabricApi().isPresent());
        assertEquals(2, plan.patches().size());
    }

    @Test
    void sameOrOlderVersionIsNotAnUpdate() {
        assertTrue(SelfUpdatePlan.create(base(), "0.1.7-S9").isEmpty());
        assertTrue(SelfUpdatePlan.create(base(), "0.1.8-S9").isEmpty());
        assertTrue(SelfUpdatePlan.create(base(), "").isEmpty());
        assertTrue(SelfUpdatePlan.create(null, "0.1.6-S9").isEmpty());
    }

    @Test
    void oldManifestWithoutCompanionInfoIsNotSelfUpdateTarget() {
        var old =
                new ClientChannel.Snapshot(
                        "1.0.5", "", ClientChannel.DEFAULT_PAGE_URL, "");
        assertTrue(SelfUpdatePlan.create(old, "0.1.6-S9").isEmpty());
    }

    @Test
    void rejectsHttpAndForeignHostsAndUserinfoAndPortsAndFragments() {
        String file = "FuguCompanion-0.1.7-S9.jar";
        assertTrue(
                SelfUpdatePlan.create(
                                withCompanion(
                                        file,
                                        "http://www.knt5.com/downloads/" + file,
                                        SHA_A,
                                        1000),
                                "0.1.6-S9")
                        .isEmpty());
        assertTrue(
                SelfUpdatePlan.create(
                                withCompanion(
                                        file,
                                        "https://evil.example.com/downloads/" + file,
                                        SHA_A,
                                        1000),
                                "0.1.6-S9")
                        .isEmpty());
        assertTrue(
                SelfUpdatePlan.create(
                                withCompanion(
                                        file,
                                        "https://user@www.knt5.com/downloads/" + file,
                                        SHA_A,
                                        1000),
                                "0.1.6-S9")
                        .isEmpty());
        assertTrue(
                SelfUpdatePlan.create(
                                withCompanion(
                                        file,
                                        "https://www.knt5.com:8443/downloads/" + file,
                                        SHA_A,
                                        1000),
                                "0.1.6-S9")
                        .isEmpty());
        assertTrue(
                SelfUpdatePlan.create(
                                withCompanion(
                                        file,
                                        "https://www.knt5.com/downloads/" + file + "#x",
                                        SHA_A,
                                        1000),
                                "0.1.6-S9")
                        .isEmpty());
        // Explicit default https port is accepted, as is the bare apex host.
        assertTrue(
                SelfUpdatePlan.create(
                                withCompanion(
                                        file,
                                        "https://knt5.com:443/downloads/" + file,
                                        SHA_A,
                                        1000),
                                "0.1.6-S9")
                        .isPresent());
    }

    @Test
    void rejectsTraversalAndNonJarFilenames() {
        String url = "https://www.knt5.com/downloads/FuguCompanion-0.1.7-S9.jar";
        assertTrue(
                SelfUpdatePlan.create(withCompanion("../evil.jar", url, SHA_A, 1000), "0.1.6-S9")
                        .isEmpty());
        assertTrue(
                SelfUpdatePlan.create(withCompanion("a/b.jar", url, SHA_A, 1000), "0.1.6-S9")
                        .isEmpty());
        assertTrue(
                SelfUpdatePlan.create(withCompanion("a\\b.jar", url, SHA_A, 1000), "0.1.6-S9")
                        .isEmpty());
        assertTrue(
                SelfUpdatePlan.create(withCompanion("evil.zip", url, SHA_A, 1000), "0.1.6-S9")
                        .isEmpty());
        assertTrue(
                SelfUpdatePlan.create(withCompanion("evil.jar\u0001", url, SHA_A, 1000), "0.1.6-S9")
                        .isEmpty());
        assertTrue(SelfUpdatePlan.isValidJarFilename("ok.jar"));
        assertTrue(SelfUpdatePlan.isValidJarFilename("FuguCompanion-0.1.7-S9.jar"));
    }

    @Test
    void rejectsQueryStringsAndWindowsReservedOrForbiddenNames() {
        String file = "FuguCompanion-0.1.7-S9.jar";
        assertTrue(
                SelfUpdatePlan.create(
                                withCompanion(
                                        file,
                                        "https://www.knt5.com/downloads/" + file + "?token=x",
                                        SHA_A,
                                        1000),
                                "0.1.6-S9")
                        .isEmpty());
        String url = "https://www.knt5.com/downloads/FuguCompanion-0.1.7-S9.jar";
        for (String reserved : new String[] {"CON.jar", "con.jar", "PRN.jar", "AUX.jar", "NUL.jar",
                "COM1.jar", "com9.jar", "LPT1.jar", "lpt9.jar"}) {
            assertFalse(SelfUpdatePlan.isValidJarFilename(reserved), reserved);
            assertTrue(
                    SelfUpdatePlan.create(withCompanion(reserved, url, SHA_A, 1000), "0.1.6-S9")
                            .isEmpty(),
                    reserved);
        }
        for (String forbidden : new String[] {"a<b.jar", "a>b.jar", "a:b.jar", "a\".jar", "a|.jar",
                "a?.jar", "a*.jar"}) {
            assertFalse(SelfUpdatePlan.isValidJarFilename(forbidden), forbidden);
        }
        // Similar but legitimate names stay valid.
        assertTrue(SelfUpdatePlan.isValidJarFilename("console.jar"));
        assertTrue(SelfUpdatePlan.isValidJarFilename("com10.jar"));
        assertTrue(SelfUpdatePlan.isValidJarFilename("nul-x.jar"));
    }

    @Test
    void rejectsBadShaAndSizeBounds() {
        String file = "FuguCompanion-0.1.7-S9.jar";
        String url = "https://www.knt5.com/downloads/" + file;
        assertTrue(SelfUpdatePlan.create(withCompanion(file, url, "xyz", 1000), "0.1.6-S9").isEmpty());
        assertTrue(
                SelfUpdatePlan.create(withCompanion(file, url, "a".repeat(63), 1000), "0.1.6-S9")
                        .isEmpty());
        assertTrue(SelfUpdatePlan.create(withCompanion(file, url, SHA_A, 0), "0.1.6-S9").isEmpty());
        assertTrue(
                SelfUpdatePlan.create(withCompanion(file, url, SHA_A, -1), "0.1.6-S9").isEmpty());
        assertTrue(
                SelfUpdatePlan.create(
                                withCompanion(file, url, SHA_A, SelfUpdatePlan.MAX_COMPANION_BYTES + 1),
                                "0.1.6-S9")
                        .isEmpty());
        assertTrue(
                SelfUpdatePlan.create(
                                withCompanion(file, url, SHA_A.toUpperCase(), 1000), "0.1.6-S9")
                        .isPresent());
    }

    @Test
    void invalidFabricApiIsDroppedButCompanionSurvives() {
        ClientChannel.Snapshot b = base();
        var snap =
                new ClientChannel.Snapshot(
                        b.installerVersion(),
                        b.downloadUrl(),
                        b.pageUrl(),
                        b.notes(),
                        b.companionVersion(),
                        b.companionFilename(),
                        b.companionUrl(),
                        b.companionPath(),
                        b.companionSha256(),
                        b.companionSizeBytes(),
                        b.fabricApiVersion(),
                        "fabric-api.jar",
                        "https://www.knt5.com/downloads/fabric-api.jar",
                        b.fabricApiPath(),
                        "not-a-sha",
                        SelfUpdatePlan.MAX_FABRIC_API_BYTES + 1);
        var plan = SelfUpdatePlan.create(snap, "0.1.6-S9").orElseThrow();
        assertTrue(plan.fabricApi().isEmpty());
        assertEquals(1, plan.patches().size());
        assertEquals(Optional.of(plan.companion()), Optional.of(plan.patches().get(0)));
    }

    @Test
    void missingFabricApiFieldsStillAllowCompanionOnlyPlan() {
        ClientChannel.Snapshot b = base();
        var snap =
                new ClientChannel.Snapshot(
                        b.installerVersion(),
                        b.downloadUrl(),
                        b.pageUrl(),
                        b.notes(),
                        b.companionVersion(),
                        b.companionFilename(),
                        b.companionUrl(),
                        b.companionPath(),
                        b.companionSha256(),
                        b.companionSizeBytes(),
                        "",
                        "",
                        "",
                        "",
                        "",
                        0L);
        var plan = SelfUpdatePlan.create(snap, "0.1.6-S9").orElseThrow();
        assertTrue(plan.fabricApi().isEmpty());
        assertEquals(1, plan.patches().size());
    }
}
