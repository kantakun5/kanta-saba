package dev.fugu.proposal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProposalSecretPolicyTest {
    private static final String REAL = "a-real-secret-0123456789";

    @Test
    void devSecretNeedsExplicitVerifyOptIn() {
        assertFalse(ProposalSecretPolicy.allowed("dev-only-change-me", false, false));
        assertTrue(ProposalSecretPolicy.allowed("dev-only-change-me", true, false));
        assertFalse(ProposalSecretPolicy.allowed("dev-only-change-me", true, true));
    }

    @Test
    void blankIsAlwaysRefused() {
        assertFalse(ProposalSecretPolicy.allowed("", true, false));
        assertFalse(ProposalSecretPolicy.allowed(null, true, false));
    }

    @Test
    void decisionToStringDoesNotLeakSecret() {
        String dummy = "dummy-secret-value-0123456789-do-not-log";
        ProposalSecretPolicy.Decision ready = ProposalSecretPolicy.accept(dummy, false, false);
        assertTrue(ready.ok());
        assertEquals(dummy, ready.secret());
        String text = ready.toString();
        assertFalse(text.contains(dummy), text);
        assertTrue(text.contains("ok=true"), text);
        assertTrue(text.contains("secret=[redacted]"), text);
        assertTrue(text.contains("devWarning=false"), text);

        // Direct construction and the dev-warning path are redacted too.
        assertFalse(new ProposalSecretPolicy.Decision(true, null, dummy, true).toString().contains(dummy));
        assertFalse(
                ProposalSecretPolicy.accept(ProposalSecretPolicy.DEV_SECRET, true, false)
                        .toString()
                        .contains(ProposalSecretPolicy.DEV_SECRET));
        // Failure decisions carry no secret and stay readable.
        String failed = ProposalSecretPolicy.accept("", false, false).toString();
        assertTrue(failed.contains("ok=false"), failed);
        assertTrue(failed.contains("code=EMPTY_SECRET"), failed);
    }

    @Test
    void realSecretIsAccepted() {
        assertTrue(ProposalSecretPolicy.allowed(REAL, false, true));
        assertTrue(ProposalSecretPolicy.allowed(REAL, false, false));
    }

    @Test
    void productionRejectsShortOrNonAsciiSecrets() {
        assertFalse(ProposalSecretPolicy.allowed("short", false, true));
        assertFalse(ProposalSecretPolicy.allowed("a-real-secret-0123456789\n", false, true));
    }

    @Test
    void resupplyPlaceholderIsRefusedEverywhere() {
        assertFalse(ProposalSecretPolicy.allowed("__RESUPPLY_REQUIRED__", true, false));
        assertFalse(ProposalSecretPolicy.allowed("__resupply_required__", false, false));
        ProposalSecretPolicy.Decision decision =
                ProposalSecretPolicy.resolve("__resupply_required__", "", Path.of("."), true, false);
        assertFalse(decision.ok());
        assertEquals("UNRESUPPLIED_PLACEHOLDER", decision.code());
        assertNull(decision.secret());
    }

    @Test
    void devSecretCaseVariantsAreRefusedEverywhere() {
        // Only the exact canonical dev secret may pass, and only on the explicit
        // non-production verify opt-in. Case variants are refused in every mode.
        assertTrue(ProposalSecretPolicy.allowed("dev-only-change-me", true, false));
        for (String variant : new String[] {
            "DEV-ONLY-CHANGE-ME", "Dev-Only-Change-Me", "dev-ONLY-change-me", " dev-only-change-me "
        }) {
            assertFalse(ProposalSecretPolicy.allowed(variant, true, false), variant);
            assertFalse(ProposalSecretPolicy.allowed(variant, false, false), variant);
            assertFalse(ProposalSecretPolicy.allowed(variant, true, true), variant);
        }
        ProposalSecretPolicy.Decision decision = ProposalSecretPolicy.resolve(
                "DEV-ONLY-CHANGE-ME", "", Path.of("."), true, false);
        assertFalse(decision.ok());
        assertEquals("DEV_SECRET_REFUSED", decision.code());
        assertNull(decision.secret());
    }

    @Test
    void knownPlaceholdersAreRefusedCaseInsensitively() {
        // Mirrors the prod-preflight-check.ps1 denylist (change-me / changeme /
        // replace-me / paste_ / your_ / your- / todo / example / daily dev marker).
        String[] placeholders = {
            "change-me",
            "CHANGE-ME",
            "Change-Me-Please-0123456789",
            "changeme",
            "ChangeMe",
            "CHANGE_ME",
            "replace-me",
            "REPLACE-ME",
            "replace_me_now_0123456789",
            "paste_your_key_here_0123456789",
            "PASTE_THE_KEY_0123456789",
            "your_api_key_here_0123456789",
            "YOUR-KEY-HERE-0123456789",
            "todo",
            "TODO",
            "example",
            "EXAMPLE",
            "fugu-daily-dev-secret",
            "FUGU-DAILY-DEV-SECRET"
        };
        for (String placeholder : placeholders) {
            assertFalse(ProposalSecretPolicy.allowed(placeholder, true, false), placeholder);
            assertFalse(ProposalSecretPolicy.allowed(placeholder, false, false), placeholder);
            assertFalse(ProposalSecretPolicy.allowed(placeholder, true, true), placeholder);
            assertFalse(ProposalSecretPolicy.allowed(placeholder, false, true), placeholder);
        }
        ProposalSecretPolicy.Decision decision = ProposalSecretPolicy.resolve(
                "CHANGE-ME", "", Path.of("."), true, false);
        assertFalse(decision.ok());
        assertEquals("PLACEHOLDER_SECRET", decision.code());
        assertNull(decision.secret());
    }

    @Test
    void placeholderFromFileIsRefusedCaseInsensitively(@TempDir Path root) throws Exception {
        Path dir = Files.createDirectories(root.resolve("ai-worker"));
        Files.writeString(dir.resolve("proposal-secret.txt"), "REPLACE-ME\n", StandardCharsets.UTF_8);
        ProposalSecretPolicy.Decision decision =
                ProposalSecretPolicy.resolve("", "ai-worker/proposal-secret.txt", root, true, false);
        assertFalse(decision.ok());
        assertEquals("PLACEHOLDER_SECRET", decision.code());
        assertNull(decision.secret());
    }

    @Test
    void externalFileWinsOverInline(@TempDir Path root) throws Exception {
        Path dir = Files.createDirectories(root.resolve("ai-worker"));
        Files.writeString(dir.resolve("proposal-secret.txt"), REAL + "\n", StandardCharsets.UTF_8);
        ProposalSecretPolicy.Decision decision =
                ProposalSecretPolicy.resolve(
                        "an-inline-secret-that-differs", "ai-worker/proposal-secret.txt", root, false, true);
        assertTrue(decision.ok());
        assertEquals(REAL, decision.secret());
        assertFalse(decision.devWarning());
    }

    @Test
    void fileContentIsBomAndCrlfNormalizedFirstLine(@TempDir Path root) throws Exception {
        Path dir = Files.createDirectories(root.resolve("ai-worker"));
        byte[] body =
                ("\uFEFF" + REAL + "\r\nsecond-line-must-be-ignored\r\n")
                        .getBytes(StandardCharsets.UTF_8);
        // Write an explicit UTF-8 BOM ahead of the content.
        byte[] withBom = new byte[body.length + 3];
        withBom[0] = (byte) 0xEF;
        withBom[1] = (byte) 0xBB;
        withBom[2] = (byte) 0xBF;
        System.arraycopy(body, 3, withBom, 3, body.length - 3);
        Files.write(dir.resolve("proposal-secret.txt"), withBom);
        ProposalSecretPolicy.Decision decision =
                ProposalSecretPolicy.resolve("", "ai-worker/proposal-secret.txt", root, false, true);
        assertTrue(decision.ok());
        assertEquals(REAL, decision.secret());
    }

    @Test
    void pathsEscapingServerRootAreRefused(@TempDir Path root) throws Exception {
        Path outside = root.getParent().resolve("outside-proposal-secret.txt");
        Files.writeString(outside, REAL + "\n", StandardCharsets.UTF_8);
        try {
            ProposalSecretPolicy.Decision relative =
                    ProposalSecretPolicy.resolve("", "../outside-proposal-secret.txt", root, false, false);
            assertFalse(relative.ok());
            assertEquals("SECRET_PATH_OUTSIDE_ROOT", relative.code());

            ProposalSecretPolicy.Decision absolute =
                    ProposalSecretPolicy.resolve("", outside.toString(), root, false, false);
            assertFalse(absolute.ok());
            assertEquals("SECRET_PATH_OUTSIDE_ROOT", absolute.code());
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void syntacticallyInvalidSecretPathFailsClosedWithoutThrowing(@TempDir Path root) {
        // NUL is rejected by Path.of on every platform (InvalidPathException); the
        // resolver must fail closed instead of letting the exception escape, and
        // must not fall back to the inline secret.
        String invalid = "ai-worker/invalid\u0000secret.txt";
        ProposalSecretPolicy.Decision decision =
                ProposalSecretPolicy.resolve(REAL, invalid, root, false, false);
        assertFalse(decision.ok());
        assertEquals("SECRET_PATH_INVALID", decision.code());
        assertNull(decision.secret());
        assertNull(ProposalSecretPolicy.resolveWithinRoot(invalid, root));

        String invalidAbsolute = root.toString() + "/invalid\u0000secret.txt";
        ProposalSecretPolicy.Decision absolute =
                ProposalSecretPolicy.resolve("", invalidAbsolute, root, false, false);
        assertFalse(absolute.ok());
        assertEquals("SECRET_PATH_INVALID", absolute.code());
        assertNull(absolute.secret());
    }

    @Test
    void absolutePathInsideRootIsAccepted(@TempDir Path root) throws Exception {
        Path file = Files.writeString(root.resolve("proposal-secret.txt"), REAL, StandardCharsets.UTF_8);
        ProposalSecretPolicy.Decision decision =
                ProposalSecretPolicy.resolve("", file.toString(), root, false, true);
        assertTrue(decision.ok());
        assertEquals(REAL, decision.secret());
    }

    @Test
    void missingFileFailsClosedWithoutInlineFallback(@TempDir Path root) {
        ProposalSecretPolicy.Decision decision =
                ProposalSecretPolicy.resolve(REAL, "ai-worker/proposal-secret.txt", root, false, false);
        assertFalse(decision.ok());
        assertEquals("SECRET_FILE_MISSING", decision.code());
        assertNull(decision.secret());
    }

    @Test
    void devAndShortSecretsFromFileFollowProductionPolicy(@TempDir Path root) throws Exception {
        Path dir = Files.createDirectories(root.resolve("ai-worker"));
        Path file = dir.resolve("proposal-secret.txt");
        Files.writeString(file, "dev-only-change-me\n", StandardCharsets.UTF_8);
        assertEquals(
                "DEV_SECRET_REFUSED",
                ProposalSecretPolicy.resolve("", "ai-worker/proposal-secret.txt", root, true, true).code());
        assertTrue(
                ProposalSecretPolicy.resolve("", "ai-worker/proposal-secret.txt", root, true, false)
                        .devWarning());

        Files.writeString(file, "short\n", StandardCharsets.UTF_8);
        assertEquals(
                "SECRET_TOO_SHORT",
                ProposalSecretPolicy.resolve("", "ai-worker/proposal-secret.txt", root, false, true).code());
        assertTrue(ProposalSecretPolicy.resolve("", "ai-worker/proposal-secret.txt", root, false, false).ok());
    }

    @Test
    void blankInlineOnlyYieldsDevSecretOnExplicitVerifyOptIn(@TempDir Path root) {
        ProposalSecretPolicy.Decision verify =
                ProposalSecretPolicy.resolve("", "", root, true, false);
        assertTrue(verify.ok());
        assertTrue(verify.devWarning());
        assertEquals("EMPTY_SECRET", ProposalSecretPolicy.resolve("", "", root, false, false).code());
        assertEquals("EMPTY_SECRET", ProposalSecretPolicy.resolve(null, null, root, true, true).code());
    }

    @Test
    void oversizedFileIsRefused(@TempDir Path root) throws Exception {
        Path dir = Files.createDirectories(root.resolve("ai-worker"));
        Files.writeString(
                dir.resolve("proposal-secret.txt"),
                "x".repeat(ProposalSecretPolicy.MAX_SECRET_FILE_BYTES + 1),
                StandardCharsets.UTF_8);
        assertEquals(
                "SECRET_TOO_LONG",
                ProposalSecretPolicy.resolve("", "ai-worker/proposal-secret.txt", root, false, false).code());
    }

    @Test
    void symlinkFilePointingOutsideRootIsRefused(@TempDir Path root) throws Exception {
        Path outside = root.getParent().resolve("outside-link-secret.txt");
        Files.writeString(outside, REAL + "\n", StandardCharsets.UTF_8);
        Path link = root.resolve("link-secret.txt");
        try {
            try {
                Files.createSymbolicLink(link, outside);
            } catch (Exception ex) {
                // Creating a file symlink needs privileges on some Windows setups; the
                // directory-junction escape test below still covers link refusal there.
                assumeTrue(false, "file symlink creation unavailable: " + ex);
            }
            ProposalSecretPolicy.Decision decision =
                    ProposalSecretPolicy.resolve("", "link-secret.txt", root, false, false);
            assertFalse(decision.ok());
            assertEquals("SECRET_PATH_OUTSIDE_ROOT", decision.code());
            assertNull(decision.secret());
        } finally {
            Files.deleteIfExists(link);
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void symlinkFilePointingInsideRootIsStillRefused(@TempDir Path root) throws Exception {
        Path real = Files.writeString(root.resolve("real-secret.txt"), REAL, StandardCharsets.UTF_8);
        Path link = root.resolve("alias-secret.txt");
        try {
            try {
                Files.createSymbolicLink(link, real);
            } catch (Exception ex) {
                assumeTrue(false, "file symlink creation unavailable: " + ex);
            }
            ProposalSecretPolicy.Decision decision =
                    ProposalSecretPolicy.resolve("", "alias-secret.txt", root, false, false);
            assertFalse(decision.ok());
            assertEquals("SECRET_PATH_OUTSIDE_ROOT", decision.code());
        } finally {
            Files.deleteIfExists(link);
            Files.deleteIfExists(real);
        }
    }

    @Test
    void junctionDirectoryEscapeIsRefused(@TempDir Path root) throws Exception {
        Path outsideDir = Files.createDirectories(root.getParent().resolve("outside-secret-dir"));
        Path outsideFile = outsideDir.resolve("proposal-secret.txt");
        Files.writeString(outsideFile, REAL + "\n", StandardCharsets.UTF_8);
        Path linkDir = root.resolve("linked-dir");
        boolean created = false;
        try {
            created = createJunction(linkDir, outsideDir);
            assumeTrue(created && Files.exists(linkDir), "directory junction creation unavailable");
            ProposalSecretPolicy.Decision decision =
                    ProposalSecretPolicy.resolve("", "linked-dir/proposal-secret.txt", root, false, false);
            assertFalse(decision.ok());
            assertEquals("SECRET_PATH_OUTSIDE_ROOT", decision.code());
            assertNull(decision.secret());
        } finally {
            deleteLinkOnly(linkDir);
            Files.deleteIfExists(outsideFile);
            Files.deleteIfExists(outsideDir);
        }
    }

    @Test
    void junctionDirectoryInsideRootIsStillRefused(@TempDir Path root) throws Exception {
        Path realDir = Files.createDirectories(root.resolve("real-dir"));
        Files.writeString(realDir.resolve("proposal-secret.txt"), REAL, StandardCharsets.UTF_8);
        Path linkDir = root.resolve("alias-dir");
        try {
            boolean created = createJunction(linkDir, realDir);
            assumeTrue(created && Files.exists(linkDir), "directory junction creation unavailable");
            ProposalSecretPolicy.Decision decision =
                    ProposalSecretPolicy.resolve("", "alias-dir/proposal-secret.txt", root, true, true);
            assertFalse(decision.ok());
            assertEquals("SECRET_PATH_OUTSIDE_ROOT", decision.code());
        } finally {
            deleteLinkOnly(linkDir);
        }
    }

    /** Creates a Windows directory junction ({@code mklink /J}); no privilege required. */
    private static boolean createJunction(Path link, Path target) {
        String os = System.getProperty("os.name", "");
        if (!os.toLowerCase(java.util.Locale.ROOT).contains("win")) {
            return false;
        }
        try {
            Process process =
                    new ProcessBuilder("cmd.exe", "/c", "mklink", "/J", link.toString(), target.toString())
                            .redirectErrorStream(true)
                            .start();
            process.getInputStream().readAllBytes();
            return process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (Exception ex) {
            return false;
        }
    }

    private static void deleteLinkOnly(Path link) throws Exception {
        // Files.delete on a junction removes the link itself, not its target.
        Files.deleteIfExists(link);
    }

    @Test
    void emptyFirstLineOfFileIsRefused(@TempDir Path root) throws Exception {
        Path dir = Files.createDirectories(root.resolve("ai-worker"));
        Files.writeString(dir.resolve("proposal-secret.txt"), "\n" + REAL + "\n", StandardCharsets.UTF_8);
        assertEquals(
                "EMPTY_SECRET",
                ProposalSecretPolicy.resolve("", "ai-worker/proposal-secret.txt", root, false, false).code());
    }
}
