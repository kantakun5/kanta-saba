package dev.fugu.companion.fabric.update;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SelfUpdatePolicyTest {
    @Test
    void allowsHttpsKnt5Hosts() {
        assertTrue(SelfUpdatePolicy.isAllowedDownloadUrl(
                "https://www.knt5.com/downloads/FuguCompanion-0.1.7-S9.jar"));
        assertTrue(SelfUpdatePolicy.isAllowedDownloadUrl("https://knt5.com/downloads/x.jar"));
        assertTrue(SelfUpdatePolicy.isAllowedDownloadUrl("https://www.knt5.com:443/downloads/x.jar"));
    }

    @Test
    void rejectsBadUrls() {
        assertFalse(SelfUpdatePolicy.isAllowedDownloadUrl("http://www.knt5.com/downloads/x.jar"));
        assertFalse(SelfUpdatePolicy.isAllowedDownloadUrl("https://evil.example/downloads/x.jar"));
        assertFalse(SelfUpdatePolicy.isAllowedDownloadUrl("https://www.knt5.com.evil.example/downloads/x.jar"));
        assertFalse(SelfUpdatePolicy.isAllowedDownloadUrl("https://www.knt5.com@evil.example/x.jar"));
        assertFalse(SelfUpdatePolicy.isAllowedDownloadUrl("https://user@www.knt5.com/downloads/x.jar"));
        assertFalse(SelfUpdatePolicy.isAllowedDownloadUrl("https://www.knt5.com:8443/downloads/x.jar"));
        assertFalse(SelfUpdatePolicy.isAllowedDownloadUrl("https://www.knt5.com/downloads/x.jar#frag"));
        assertFalse(SelfUpdatePolicy.isAllowedDownloadUrl("https://www.knt5.com/downloads/x jar"));
        assertFalse(SelfUpdatePolicy.isAllowedDownloadUrl("https://www.knt5.com\\downloads\\x.jar"));
        assertFalse(SelfUpdatePolicy.isAllowedDownloadUrl(null));
        assertFalse(SelfUpdatePolicy.isAllowedDownloadUrl(""));
    }

    @Test
    void validatesSha256() {
        assertTrue(SelfUpdatePolicy.isValidSha256("a".repeat(64)));
        assertTrue(SelfUpdatePolicy.isValidSha256("A".repeat(64)));
        assertFalse(SelfUpdatePolicy.isValidSha256("a".repeat(63)));
        assertFalse(SelfUpdatePolicy.isValidSha256("g".repeat(64)));
        assertFalse(SelfUpdatePolicy.isValidSha256(null));
    }

    @Test
    void validatesJarFilename() {
        assertTrue(SelfUpdatePolicy.isValidJarFilename("FuguCompanion-0.1.7-S9.jar"));
        assertFalse(SelfUpdatePolicy.isValidJarFilename("../evil.jar"));
        assertFalse(SelfUpdatePolicy.isValidJarFilename("dir/evil.jar"));
        assertFalse(SelfUpdatePolicy.isValidJarFilename("dir\\evil.jar"));
        assertFalse(SelfUpdatePolicy.isValidJarFilename("a..jar"));
        assertFalse(SelfUpdatePolicy.isValidJarFilename("evil.zip"));
        assertFalse(SelfUpdatePolicy.isValidJarFilename(".jar"));
        assertFalse(SelfUpdatePolicy.isValidJarFilename("evil\u0001.jar"));
        assertFalse(SelfUpdatePolicy.isValidJarFilename("evil:stream.jar"));
    }

    @Test
    void validatesPatchSizeLimits() {
        String sha = "a".repeat(64);
        String url = "https://www.knt5.com/downloads/x.jar";
        SelfUpdatePolicy.validatePatch("x.jar", url, sha, SelfUpdatePolicy.MAX_PATCH_BYTES);
        assertThrows(IllegalArgumentException.class,
                () -> SelfUpdatePolicy.validatePatch("x.jar", url, sha, 0));
        assertThrows(IllegalArgumentException.class,
                () -> SelfUpdatePolicy.validatePatch("x.jar", url, sha, SelfUpdatePolicy.MAX_PATCH_BYTES + 1));
        assertThrows(IllegalArgumentException.class,
                () -> SelfUpdatePolicy.validatePatch("x.jar", url, "short", 10));
    }
}
