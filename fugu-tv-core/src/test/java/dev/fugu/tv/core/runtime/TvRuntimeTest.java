package dev.fugu.tv.core.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class TvRuntimeTest {
    private static final String SHA_A = "a".repeat(64);
    private static final String SHA_B = "0123456789abcdef".repeat(4);

    @Test
    void windowsX64IsAutoCandidateOtherOsAreUserPathOnly() {
        assertEquals(TvBinaryManifest.PlacementPolicy.AUTO_USER_DIR_CANDIDATE,
                TvBinaryManifest.placementPolicyFor("Windows 11", "amd64"));
        assertEquals(TvBinaryManifest.PlacementPolicy.AUTO_USER_DIR_CANDIDATE,
                TvBinaryManifest.placementPolicyFor("Windows 10", "x86_64"));
        assertEquals(TvBinaryManifest.PlacementPolicy.USER_PATH_ONLY,
                TvBinaryManifest.placementPolicyFor("Windows 11", "aarch64"));
        assertEquals(TvBinaryManifest.PlacementPolicy.USER_PATH_ONLY,
                TvBinaryManifest.placementPolicyFor("Linux", "x86_64"));
        assertEquals(TvBinaryManifest.PlacementPolicy.USER_PATH_ONLY,
                TvBinaryManifest.placementPolicyFor("Mac OS X", "x86_64"));
    }

    @Test
    void autoDownloadFailsClosedWithoutConfirmedPins() {
        TvBinaryManifest unconfirmed = TvBinaryManifest.windowsX64Candidate("tv-helper", "1.0", "https://example.com",
                "MIT", "", "", "https://downloads.example.com/helper.zip");
        assertFalse(unconfirmed.isAutoDownloadAllowed());
        assertFalse(unconfirmed.isArchivePinConfirmed());

        TvBinaryManifest archiveOnly = TvBinaryManifest.windowsX64Candidate("tv-helper", "1.0",
                "https://example.com", "MIT", SHA_A, "", "https://downloads.example.com/helper.zip");
        assertFalse(archiveOnly.isAutoDownloadAllowed());

        TvBinaryManifest confirmed = TvBinaryManifest.windowsX64Candidate("tv-helper", "1.0",
                "https://example.com", "MIT", SHA_A, SHA_B, "https://downloads.example.com/helper.zip");
        assertTrue(confirmed.isAutoDownloadAllowed());
        assertTrue(confirmed.isArchivePinConfirmed());
        assertTrue(confirmed.isExecutablePinConfirmed());
        // archive and executable pins stay separate fields
        assertEquals(SHA_A, confirmed.archiveSha256Hex());
        assertEquals(SHA_B, confirmed.executableSha256Hex());

        // non-HTTPS archive URL disables even with pins
        TvBinaryManifest http = TvBinaryManifest.windowsX64Candidate("tv-helper", "1.0", "https://example.com",
                "MIT", SHA_A, SHA_B, "http://downloads.example.com/helper.zip");
        assertFalse(http.isAutoDownloadAllowed());

        // malformed pin is not a confirmation
        TvBinaryManifest badPin = TvBinaryManifest.windowsX64Candidate("tv-helper", "1.0", "https://example.com",
                "MIT", "not-hex", SHA_B, "https://downloads.example.com/helper.zip");
        assertFalse(badPin.isAutoDownloadAllowed());

        // Linux manifest with pins is still user-path only
        TvBinaryManifest linux = TvBinaryManifest.forOperatingSystem("tv-helper", "1.0", "https://example.com", "MIT",
                "Linux", "x86_64", SHA_A, SHA_B, "https://downloads.example.com/helper");
        assertEquals(TvBinaryManifest.PlacementPolicy.USER_PATH_ONLY, linux.placementPolicy());
        assertFalse(linux.isAutoDownloadAllowed());
    }

    @Test
    void processArgsBuilderAddsTerminatorAndValidatesUserValues() {
        TvProcessArgs args = TvProcessArgs.builder()
                .addFixedFlag("--no-config")
                .addFixedFlag("--format=best")
                .addUserValue("https://example.com/video.mp4")
                .addUserValue("plain-value")
                .build();
        assertEquals(List.of("--no-config", "--format=best", "--", "https://example.com/video.mp4", "plain-value"),
                args.arguments());

        TvProcessArgs viaFactory = TvProcessArgs.withUserValues(
                List.of("--format=best"), List.of("abc"));
        assertEquals(List.of("--format=best", "--", "abc"), viaFactory.arguments());

        // dangerous flags rejected everywhere, --proto in particular
        assertThrows(IllegalArgumentException.class, () -> TvProcessArgs.builder().addFixedFlag("--proto"));
        assertThrows(IllegalArgumentException.class, () -> TvProcessArgs.builder().addFixedFlag("--proto=all"));
        assertThrows(IllegalArgumentException.class, () -> TvProcessArgs.fixed("--exec", "id"));
        assertThrows(IllegalArgumentException.class, () -> TvProcessArgs.fixed("--config", "x"));
        assertThrows(IllegalArgumentException.class, () -> TvProcessArgs.fixed("-o", "out"));

        // user values: leading dash / newline / NUL / control / blank rejected
        assertThrows(IllegalArgumentException.class, () -> TvProcessArgs.builder().addUserValue("-rf"));
        assertThrows(IllegalArgumentException.class, () -> TvProcessArgs.builder().addUserValue("--exec"));
        assertThrows(IllegalArgumentException.class, () -> TvProcessArgs.builder().addUserValue("a\nb"));
        assertThrows(IllegalArgumentException.class, () -> TvProcessArgs.builder().addUserValue("a\0b"));
        assertThrows(IllegalArgumentException.class, () -> TvProcessArgs.builder().addUserValue(""));
        assertThrows(IllegalArgumentException.class, () -> TvProcessArgs.builder().addUserValue("  "));

        // fixed positional value with leading dash rejected; newline in fixed arg rejected
        assertThrows(IllegalArgumentException.class, () -> TvProcessArgs.fixed("value\nnext"));
        assertThrows(IllegalArgumentException.class, () -> TvProcessArgs.of(List.of("--format=best", "-123")));
    }
}
