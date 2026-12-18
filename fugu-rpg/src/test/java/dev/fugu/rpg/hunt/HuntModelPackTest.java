package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-221 §3.6 HuntModelPack: 2x2 key table, gateway-path containment, ZIP gate, mirror failure. */
class HuntModelPackTest {
    @TempDir Path tmp;

    private Path target() {
        return tmp.resolve("target");
    }

    private Path writeZip(Path zipPath, boolean includeMcmeta) throws IOException {
        if (zipPath.getParent() != null) {
            Files.createDirectories(zipPath.getParent());
        }
        try (OutputStream out = Files.newOutputStream(zipPath);
                ZipOutputStream zip = new ZipOutputStream(out)) {
            if (includeMcmeta) {
                zip.putNextEntry(new ZipEntry("pack.mcmeta"));
                zip.write("{\"pack\":{\"pack_format\":48}}".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            zip.putNextEntry(new ZipEntry("assets/example/model.json"));
            zip.write("{}".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return zipPath;
    }

    @Test
    void resolveTargetRootAbsolutizesRelativeDataFolder() {
        // Regression (Paper 26.2): getDataFolder() returns relative "plugins\FuguRpg",
        // so parent-of-parent on the raw path is null and mirror mode failed closed.
        Path relative = Path.of("plugins", "FuguRpg");
        Path expected =
                relative.toAbsolutePath().normalize().getParent().getParent();
        Path actual = HuntModelPack.resolveTargetRoot(relative);
        assertNotNull(actual);
        assertTrue(actual.isAbsolute());
        assertEquals(expected, actual);
        // An already-absolute data folder derives the same target root.
        assertEquals(
                expected,
                HuntModelPack.resolveTargetRoot(relative.toAbsolutePath().normalize()));
        // Unavailable parent chain collapses to null instead of throwing.
        assertNull(HuntModelPack.resolveTargetRoot(null));
        assertNull(HuntModelPack.resolveTargetRoot(relative.toAbsolutePath().getRoot()));
    }

    @Test
    void twoByTwoKeyTableCoversEveryCell() {
        Path root = target();

        // enabled=false: every gateway-path / port combination is disabled, never HTTP/mirror.
        for (String gateway : new String[] {"", "media-gateway/packs/FuguHuntBossPack.zip"}) {
            for (int port : new int[] {0, -1, 8166, 65536}) {
                HuntModelPack.PackDecision decision =
                        HuntModelPack.decidePackMode(false, gateway, port, "http://gw/packs", root);
                assertEquals(
                        HuntModelPack.PackMode.DISABLED,
                        decision.mode(),
                        "enabled=false gateway=" + gateway + " port=" + port);
                assertEquals("", decision.mirrorUrl());
            }
        }

        // enabled=true + gateway path (mirror): port validity is irrelevant, mirror wins.
        for (int port : new int[] {0, -1, 8166, 65536}) {
            HuntModelPack.PackDecision decision =
                    HuntModelPack.decidePackMode(
                            true,
                            "media-gateway/packs/FuguHuntBossPack.zip",
                            port,
                            "http://gw/packs",
                            root);
            assertEquals(HuntModelPack.PackMode.MIRROR, decision.mode(), "port=" + port);
            assertTrue(decision.mirrorPath().isPresent());
            assertEquals("http://gw/packs/FuguHuntBossPack.zip", decision.mirrorUrl());
        }

        // enabled=true + blank gateway path (traditional): only 1..65535 starts built-in HTTP.
        for (int port : new int[] {0, -1, 65536, 70000}) {
            assertEquals(
                    HuntModelPack.PackMode.FAIL_CLOSED,
                    HuntModelPack.decidePackMode(true, "", port, "", root).mode(),
                    "invalid port=" + port);
        }
        for (int port : new int[] {1, 8166, 65535}) {
            assertEquals(
                    HuntModelPack.PackMode.TRADITIONAL,
                    HuntModelPack.decidePackMode(true, "", port, "", root).mode(),
                    "valid port=" + port);
        }
        assertTrue(HuntModelPack.isValidHttpPort(1));
        assertTrue(HuntModelPack.isValidHttpPort(65535));
        assertFalse(HuntModelPack.isValidHttpPort(0));
        assertFalse(HuntModelPack.isValidHttpPort(65536));

        // Mirror mode with a blank public base URL fails closed (no built-in fallback).
        assertEquals(
                HuntModelPack.PackMode.FAIL_CLOSED,
                HuntModelPack.decidePackMode(
                                true,
                                "media-gateway/packs/FuguHuntBossPack.zip",
                                8166,
                                "",
                                root)
                        .mode());
    }

    @Test
    void gatewayPathContainmentAndPublicUrlNormalization() throws Exception {
        Path root = Files.createDirectories(target());

        // Relative inside, with redundant segments that still normalize inside the target.
        assertTrue(
                HuntModelPack.resolveGatewayPath(root, "media-gateway/packs/X.zip").isPresent());
        assertTrue(
                HuntModelPack.resolveGatewayPath(root, "media-gateway/../media-gateway/packs/X.zip")
                        .isPresent());
        // Relative escapes are refused without exception.
        assertTrue(HuntModelPack.resolveGatewayPath(root, "../outside.zip").isEmpty());
        assertTrue(
                HuntModelPack.resolveGatewayPath(root, "media-gateway/../../outside.zip").isEmpty());
        assertTrue(HuntModelPack.resolveGatewayPath(root, "").isEmpty());
        assertTrue(HuntModelPack.resolveGatewayPath(root, "   ").isEmpty());

        // Absolute paths: inside (even redundant) is allowed, outside is refused.
        Path insideAbsolute = root.resolve("media-gateway/packs/FuguHuntBossPack.zip");
        assertEquals(
                insideAbsolute.toAbsolutePath().normalize(),
                HuntModelPack.resolveGatewayPath(root, insideAbsolute.toString()).orElseThrow());
        Path outsideAbsolute = tmp.resolve("outside/FuguHuntBossPack.zip");
        assertTrue(HuntModelPack.resolveGatewayPath(root, outsideAbsolute.toString()).isEmpty());
        Path redundantInside =
                root.resolve("media-gateway/../media-gateway/packs/X.zip").normalize();
        assertTrue(
                HuntModelPack.resolveGatewayPath(root, redundantInside.toString()).isPresent());

        // Outside paths fail closed at the decision layer too (never traditional fallback).
        assertEquals(
                HuntModelPack.PackMode.FAIL_CLOSED,
                HuntModelPack.decidePackMode(true, "../outside.zip", 8166, "http://gw/packs", root)
                        .mode());

        // Public base URL: every trailing slash is stripped before joining the basename.
        assertEquals(
                "http://gw/packs/FuguHuntBossPack.zip",
                HuntModelPack.mirrorUrl("http://gw/packs///", insideAbsolute));
        assertEquals(
                "http://gw/packs/FuguHuntBossPack.zip",
                HuntModelPack.mirrorUrl("http://gw/packs/", insideAbsolute));
        assertEquals(
                "http://gw/packs/FuguHuntBossPack.zip",
                HuntModelPack.mirrorUrl("http://gw/packs", insideAbsolute));
        assertEquals("", HuntModelPack.stripTrailingSlashes(""));
        assertEquals("abc", HuntModelPack.stripTrailingSlashes("abc//"));
    }

    @Test
    void gatewayPathJunctionEscapeIsRefusedOnWindows() throws Exception {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) {
            return;
        }
        Path root = Files.createDirectories(target());
        Path outside = Files.createDirectories(tmp.resolve("junction-outside"));
        Path junction = root.resolve("link");
        Process linker =
                new ProcessBuilder(
                                "cmd",
                                "/c",
                                "mklink",
                                "/J",
                                junction.toAbsolutePath().toString(),
                                outside.toAbsolutePath().toString())
                        .redirectErrorStream(true)
                        .start();
        if (linker.waitFor() != 0) {
            return; // junction creation unavailable in this environment
        }
        assertTrue(
                HuntModelPack.resolveGatewayPath(root, "link/evil.zip").isEmpty(),
                "a junction under the target pointing outside must be refused");
    }

    @Test
    void packZipValidationRequiresReadableZipWithPackMcmeta() throws Exception {
        assertTrue(HuntModelPack.isValidPackZip(writeZip(tmp.resolve("ok.zip"), true)));
        assertFalse(HuntModelPack.isValidPackZip(writeZip(tmp.resolve("no-meta.zip"), false)));

        Path zero = tmp.resolve("zero.zip");
        Files.write(zero, new byte[0]);
        assertFalse(HuntModelPack.isValidPackZip(zero));

        Path corrupt = tmp.resolve("corrupt.zip");
        Files.write(corrupt, "not a zip at all".getBytes(StandardCharsets.UTF_8));
        assertFalse(HuntModelPack.isValidPackZip(corrupt));

        Path valid = writeZip(tmp.resolve("truncated.zip"), true);
        byte[] bytes = Files.readAllBytes(valid);
        Path truncated = tmp.resolve("truncated-half.zip");
        Files.write(truncated, java.util.Arrays.copyOf(bytes, bytes.length / 2));
        assertFalse(HuntModelPack.isValidPackZip(truncated));

        assertFalse(HuntModelPack.isValidPackZip(tmp.resolve("missing.zip")));

        // Empty zip (no entries at all).
        Path emptyZip = tmp.resolve("empty.zip");
        try (OutputStream out = Files.newOutputStream(emptyZip);
                ZipOutputStream zip = new ZipOutputStream(out)) {
            // no entries
        }
        assertFalse(HuntModelPack.isValidPackZip(emptyZip));
    }

    @Test
    void mirrorSuccessWritesAtomicallyAndCreatesParents() throws Exception {
        Path source = writeZip(target().resolve("plugins/BetterModel/build.zip"), true);
        Path mirror = target().resolve("media-gateway/packs/nested/FuguHuntBossPack.zip");
        HuntModelPack pack =
                new HuntModelPack(source, mirror, "http://gw/packs/FuguHuntBossPack.zip");

        assertTrue(pack.reloadZip());
        assertEquals("http://gw/packs/FuguHuntBossPack.zip", pack.packUrl());
        assertArrayEquals(Files.readAllBytes(source), pack.packZip());
        assertEquals(20, pack.packSha1().length);
        assertArrayEquals(
                MessageDigest.getInstance("SHA-1").digest(Files.readAllBytes(source)),
                pack.packSha1());
        assertArrayEquals(Files.readAllBytes(source), Files.readAllBytes(mirror));
        assertFalse(
                Files.exists(mirror.resolveSibling("FuguHuntBossPack.zip.tmp")),
                "tmp file must not remain after atomic move");

        // A second reload with unchanged source and current mirror stays successful.
        assertTrue(pack.reloadZip());
        assertArrayEquals(Files.readAllBytes(source), Files.readAllBytes(mirror));
    }

    @Test
    void mirrorFailureClearsMemoryAndDeletesStaleMirror() throws Exception {
        Path source = writeZip(target().resolve("plugins/BetterModel/build.zip"), true);
        Path mirror = target().resolve("media-gateway/packs/FuguHuntBossPack.zip");
        HuntModelPack pack =
                new HuntModelPack(source, mirror, "http://gw/packs/FuguHuntBossPack.zip");
        assertTrue(pack.reloadZip());
        assertTrue(Files.isRegularFile(mirror));

        // Source becomes corrupt: memory is cleared and the stale mirror is deleted (404-ised),
        // with no fall-back state left behind.
        Files.write(source, "corrupted".getBytes(StandardCharsets.UTF_8));
        assertFalse(pack.reloadZip());
        assertEquals("", pack.packUrl());
        assertEquals(0, pack.packZip().length);
        assertEquals(0, pack.packSha1().length);
        assertFalse(Files.exists(mirror), "stale mirror must be deleted on failure");

        // Missing source from the start: same fail-closed outcome, pre-seeded mirror removed.
        Files.writeString(mirror, "stale", StandardCharsets.UTF_8);
        HuntModelPack missing =
                new HuntModelPack(
                        target().resolve("plugins/BetterModel/absent.zip"),
                        mirror,
                        "http://gw/packs/FuguHuntBossPack.zip");
        assertFalse(missing.reloadZip());
        assertEquals("", missing.packUrl());
        assertEquals(0, missing.packZip().length);
        assertEquals(0, missing.packSha1().length);
        assertFalse(Files.exists(mirror));

        // Valid zip without pack.mcmeta is also a failure (never mirrored).
        Path noMeta = writeZip(target().resolve("plugins/BetterModel/no-meta.zip"), false);
        HuntModelPack invalid =
                new HuntModelPack(noMeta, mirror, "http://gw/packs/FuguHuntBossPack.zip");
        assertFalse(invalid.reloadZip());
        assertFalse(Files.exists(mirror));
    }

    @Test
    void mirrorStaleFileIsDiscardedWhenBetterModelUnavailable() throws Exception {
        // Config resolution (valid mirror settings) is independent of BetterModel
        // availability: with BetterModel absent the source is unavailable and the
        // stale mirror must be deleted (404-ised), mirroring start()'s ordering.
        HuntModelPack.PackDecision decision =
                HuntModelPack.decidePackMode(
                        true,
                        "media-gateway/packs/FuguHuntBossPack.zip",
                        8166,
                        "http://gw/packs///",
                        target());
        assertEquals(HuntModelPack.PackMode.MIRROR, decision.mode());
        assertFalse(HuntModelPack.isMirrorSourceUnavailable(decision, true));
        assertTrue(HuntModelPack.isMirrorSourceUnavailable(decision, false));
        assertFalse(
                HuntModelPack.isMirrorSourceUnavailable(
                        HuntModelPack.decidePackMode(true, "", 0, "", target()), false));

        Path mirror = target().resolve("media-gateway/packs/FuguHuntBossPack.zip");
        Files.createDirectories(mirror.getParent());
        Files.writeString(mirror, "stale-bytes", StandardCharsets.UTF_8);
        HuntModelPack pack =
                new HuntModelPack(
                        target().resolve("plugins/BetterModel/build.zip"),
                        mirror,
                        "http://gw/packs/FuguHuntBossPack.zip");
        pack.discardStaleMirror();
        assertFalse(Files.exists(mirror), "stale mirror must be deleted when source unavailable");
        assertEquals("", pack.packUrl());
        assertEquals(0, pack.packZip().length);
        assertEquals(0, pack.packSha1().length);
    }

    @Test
    void traditionalReloadReadsBytesWithoutMirror() throws Exception {
        Path source = writeZip(target().resolve("plugins/BetterModel/build.zip"), true);
        HuntModelPack pack = new HuntModelPack(source, null, "");
        assertFalse(pack.mirrorMode());
        assertTrue(pack.reloadZip());
        assertArrayEquals(Files.readAllBytes(source), pack.packZip());
        assertEquals(20, pack.packSha1().length);
        assertFalse(pack.httpRunning());
    }

    @Test
    void bundledConfigDefaultsKeepBothNewKeysBlank() throws Exception {
        String config;
        try (InputStream in = HuntModelPack.class.getResourceAsStream("/config.yml")) {
            assertTrue(in != null, "config.yml must be on the test classpath");
            config = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertTrue(config.contains("model-pack-gateway-path: \"\""), config);
        assertTrue(config.contains("model-pack-public-base-url: \"\""), config);
    }
}
