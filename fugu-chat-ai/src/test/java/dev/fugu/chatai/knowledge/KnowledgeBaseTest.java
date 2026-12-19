package dev.fugu.chatai.knowledge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.chatai.ChatAiConfig;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KnowledgeBaseTest {

    @TempDir Path tempDir;

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static Function<String, InputStream> opener(Map<String, byte[]> resources) {
        return path -> {
            byte[] bytes = resources.get(path);
            return bytes == null ? null : new ByteArrayInputStream(bytes);
        };
    }

    private Map<String, byte[]> bundledResources() {
        Map<String, byte[]> resources = new HashMap<>();
        resources.put("knowledge/01-basics.md", utf8("# はじめに\n基本操作の案内です。"));
        resources.put("knowledge/02-commands.md", utf8("# コマンド\n釣りの大会コマンドです。"));
        return resources;
    }

    private KnowledgeBase bundledBase() {
        KnowledgeBase base = new KnowledgeBase(new ChatAiConfig.Knowledge("", false));
        base.reload(opener(bundledResources()));
        return base;
    }

    @Test
    void bundledCanonicalNamesNumberedInOrder() {
        KnowledgeBase base = bundledBase();
        assertEquals(2, base.size());
        assertEquals("bundled:2", base.adoptedVersion());
        assertEquals(1, base.docs().get(0).number());
        assertEquals("はじめに", base.docs().get(0).title());
        assertEquals("コマンド", base.byNumber(2).orElseThrow().title());
        assertTrue(base.byNumber(3).isEmpty());
        assertEquals(1, base.search("釣り", 3).size());
        assertEquals(0, base.search("存在しない語句qqq", 3).size());
    }

    @Test
    void indexResourceOverridesCanonicalList() {
        Map<String, byte[]> resources = bundledResources();
        resources.put("knowledge/index.txt", utf8("99-custom.md\n"));
        resources.put("knowledge/99-custom.md", utf8("# カスタム\n本文です。"));
        KnowledgeBase base = new KnowledgeBase(new ChatAiConfig.Knowledge("", false));
        base.reload(opener(resources));
        assertEquals(1, base.size());
        assertEquals("99-custom.md", base.docs().get(0).fileName());
        assertEquals("カスタム", base.docs().get(0).title());
    }

    @Test
    void reloadToEmptyIsNotStale() {
        KnowledgeBase base = bundledBase();
        base.reload(opener(Map.of()));
        assertEquals(0, base.size());
        assertEquals("bundled:0", base.adoptedVersion());
    }

    private record ExternalFixture(Path dir, Map<String, byte[]> files) {}

    private ExternalFixture writeExternal(Map<String, String> contents) throws Exception {
        Path dir = tempDir.resolve("external-knowledge");
        Files.createDirectories(dir);
        Map<String, byte[]> written = new HashMap<>();
        StringBuilder manifest = new StringBuilder("{\"version\":\"2026-01\",\"files\":[");
        boolean first = true;
        for (Map.Entry<String, String> entry : contents.entrySet()) {
            byte[] bytes = utf8(entry.getValue());
            Files.write(dir.resolve(entry.getKey()), bytes);
            written.put(entry.getKey(), bytes);
            if (!first) {
                manifest.append(',');
            }
            first = false;
            manifest.append("{\"name\":\"").append(entry.getKey()).append("\"")
                    .append(",\"sha256\":\"").append(sha256(bytes)).append("\"")
                    .append(",\"size\":").append(bytes.length).append('}');
        }
        manifest.append("]}");
        byte[] manifestBytes = utf8(manifest.toString());
        Files.write(dir.resolve("manifest.json"), manifestBytes);
        Path anchor = dir.getParent().resolve(dir.getFileName() + ".manifest.sha256");
        Files.writeString(anchor, sha256(manifestBytes), StandardCharsets.UTF_8);
        return new ExternalFixture(dir, written);
    }

    private KnowledgeBase externalBase(Path dir, boolean allow) {
        return new KnowledgeBase(new ChatAiConfig.Knowledge(dir.toString(), allow));
    }

    @Test
    void verifiedExternalDirectoryIsAdopted() throws Exception {
        ExternalFixture fixture =
                writeExternal(
                        Map.of(
                                "01-guide.md", "# 外部ガイド\n外部の本文です。",
                                "02-note.md", "# メモ\n釣りのコツです。"));
        KnowledgeBase base = externalBase(fixture.dir(), true);
        base.reload(opener(bundledResources()));
        assertEquals("external:2026-01:2", base.adoptedVersion());
        assertEquals("外部ガイド", base.docs().get(0).title());
        assertEquals(1, base.search("釣り", 3).size());
    }

    @Test
    void tamperedExternalFallsBackToBundled() throws Exception {
        ExternalFixture fixture = writeExternal(Map.of("01-guide.md", "# 外部ガイド\n本文です。"));
        Files.writeString(fixture.dir().resolve("01-guide.md"), "# 外部ガイド\n改ざん本文です。", StandardCharsets.UTF_8);
        KnowledgeBase base = externalBase(fixture.dir(), true);
        base.reload(opener(bundledResources()));
        assertEquals("bundled:2", base.adoptedVersion());
        assertEquals("はじめに", base.docs().get(0).title());
    }

    @Test
    void externalRequiresPermissionAndManifest() throws Exception {
        ExternalFixture fixture = writeExternal(Map.of("01-guide.md", "# 外部ガイド\n本文です。"));

        KnowledgeBase notAllowed = externalBase(fixture.dir(), false);
        notAllowed.reload(opener(bundledResources()));
        assertEquals("bundled:2", notAllowed.adoptedVersion());

        Files.delete(fixture.dir().resolve("manifest.json"));
        KnowledgeBase missing = externalBase(fixture.dir(), true);
        missing.reload(opener(bundledResources()));
        assertEquals("bundled:2", missing.adoptedVersion());
    }

    @Test
    void oversizeAndUnlistedExternalFilesFallBack() throws Exception {
        ExternalFixture oversize =
                writeExternal(Map.of("01-big.md", "# 大\n" + "あ".repeat(300_000)));
        KnowledgeBase base = externalBase(oversize.dir(), true);
        base.reload(opener(bundledResources()));
        assertEquals("bundled:2", base.adoptedVersion());

        ExternalFixture extra = writeExternal(Map.of("01-guide.md", "# 外部ガイド\n本文です。"));
        Files.writeString(extra.dir().resolve("02-unlisted.md"), "# 未収録\n本文", StandardCharsets.UTF_8);
        KnowledgeBase extraBase = externalBase(extra.dir(), true);
        extraBase.reload(opener(bundledResources()));
        assertEquals("bundled:2", extraBase.adoptedVersion());
    }

    @Test
    void symlinkedExternalFileFallsBack() throws Exception {
        ExternalFixture fixture = writeExternal(Map.of("01-guide.md", "# 外部ガイド\n本文です。"));
        Path outside = tempDir.resolve("outside.md");
        Files.writeString(outside, "# 外部\n本文", StandardCharsets.UTF_8);
        boolean created;
        try {
            Files.createSymbolicLink(fixture.dir().resolve("02-link.md"), outside);
            created = true;
        } catch (Exception unsupported) {
            created = false;
        }
        Assumptions.assumeTrue(created, "symlink creation unsupported in this environment");
        KnowledgeBase base = externalBase(fixture.dir(), true);
        base.reload(opener(bundledResources()));
        assertEquals("bundled:2", base.adoptedVersion());
    }

    @Test
    void invalidUtf8BundledFileIsSkipped() {
        Map<String, byte[]> resources = bundledResources();
        resources.put("knowledge/03-life-jobs.md", new byte[] {(byte) 0xFF, (byte) 0xFE, 0x41});
        KnowledgeBase base = new KnowledgeBase(new ChatAiConfig.Knowledge("", false));
        base.reload(opener(resources));
        assertEquals(2, base.size());
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
