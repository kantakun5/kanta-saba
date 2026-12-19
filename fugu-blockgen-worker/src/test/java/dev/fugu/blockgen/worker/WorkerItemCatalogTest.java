package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.ModelItemHint;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-268: strict item-catalog parsing/loading (fixed messages, no echo). */
class WorkerItemCatalogTest {

    @TempDir Path tempDir;

    private static String entry(int i) {
        return "{\"id\":\"fugu_raid:item" + i + "\",\"name\":\"Item " + i + "\",\"colorRgb\":" + (1000 + i) + "}";
    }

    private static String arrayOf(int count) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < count; i++) {
            if (i > 0) sb.append(',');
            sb.append(entry(i));
        }
        return sb.append(']').toString();
    }

    private static IllegalArgumentException assertInvalid(Runnable action) {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, action::run);
        assertEquals("item catalog is invalid", ex.getMessage());
        return ex;
    }

    @Test
    void parseJsonAcceptsValidAndEmptyArrays() {
        List<ModelItemHint> parsed = WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:ruby_orb\",\"name\":\"Ruby Orb\",\"colorRgb\":16711680},"
                        + "{\"id\":\"fugu_raid:lens\",\"name\":\"Abyssal Lens\",\"colorRgb\":10597059}]");
        assertEquals(2, parsed.size());
        assertEquals(new ModelItemHint("fugu_raid:ruby_orb", "Ruby Orb", 16711680), parsed.get(0));
        assertEquals("fugu_raid:lens", parsed.get(1).id());
        assertTrue(WorkerItemCatalog.parseJson("[]").isEmpty());
        assertEquals(32, WorkerItemCatalog.parseJson(arrayOf(32)).size(), "32 entries are allowed");
    }

    @Test
    void parseListAcceptsStrictJsonArrayValue() {
        List<Object> raw = StrictJson.asArray(StrictJson.parse(arrayOf(1)), "itemCatalog");
        assertEquals(1, WorkerItemCatalog.parseList(raw).size());
        assertTrue(WorkerItemCatalog.parseList(List.of()).isEmpty());
    }

    @Test
    void rejectsNullNonArrayTooManyAndDuplicateIds() {
        assertInvalid(() -> WorkerItemCatalog.parseJson(null));
        assertInvalid(() -> WorkerItemCatalog.parseJson("{\"id\":\"fugu_raid:x\"}"));
        assertInvalid(() -> WorkerItemCatalog.parseJson("\"fugu_raid:x\""));
        assertInvalid(() -> WorkerItemCatalog.parseJson("123"));
        IllegalArgumentException ex = assertInvalid(() -> WorkerItemCatalog.parseJson(arrayOf(33)));
        assertFalse(ex.getMessage().contains("fugu_raid:item32"), "entries must not be echoed");
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:dup\",\"name\":\"One\",\"colorRgb\":1},"
                        + "{\"id\":\"fugu_raid:dup\",\"name\":\"Two\",\"colorRgb\":2}]"));
        assertInvalid(() -> WorkerItemCatalog.parseList(null));
    }

    @Test
    void rejectsUnknownMissingNullAndWrongTypedFields() {
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:x\",\"name\":\"X\",\"colorRgb\":1,\"extra\":1}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:x\",\"colorRgb\":1}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"name\":\"X\",\"colorRgb\":1}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:x\",\"name\":\"X\"}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":null,\"name\":\"X\",\"colorRgb\":1}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:x\",\"name\":null,\"colorRgb\":1}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:x\",\"name\":\"X\",\"colorRgb\":null}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":7,\"name\":\"X\",\"colorRgb\":1}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:x\",\"name\":7,\"colorRgb\":1}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:x\",\"name\":\"X\",\"colorRgb\":\"1\"}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:x\",\"name\":\"X\",\"colorRgb\":1.5}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:x\",\"name\":\"X\",\"colorRgb\":true}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson("[null]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson("[\"fugu_raid:x\"]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson("not json"));
        assertInvalid(() -> WorkerItemCatalog.parseJson("[] trailing"));
    }

    @Test
    void rejectsInvalidIdNameAndColorWithoutEcho() {
        String marker = "MARKER-ID-XYZ";
        IllegalArgumentException ex = assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"" + marker + "\",\"name\":\"X\",\"colorRgb\":1}]"));
        assertFalse(ex.getMessage().contains(marker));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"FUGU_RAID:X\",\"name\":\"X\",\"colorRgb\":1}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"nocolon\",\"name\":\"X\",\"colorRgb\":1}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:\",\"name\":\"X\",\"colorRgb\":1}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:x\",\"name\":\"\",\"colorRgb\":1}]"));
        // Control character in name (via JSON unicode escape) is a prompt-injection guard.
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:x\",\"name\":\"Bad\\u0001Name\",\"colorRgb\":1}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:x\",\"name\":\"" + "n".repeat(65) + "\",\"colorRgb\":1}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:x\",\"name\":\"X\",\"colorRgb\":-1}]"));
        assertInvalid(() -> WorkerItemCatalog.parseJson(
                "[{\"id\":\"fugu_raid:x\",\"name\":\"X\",\"colorRgb\":16777216}]"));
    }

    @Test
    void loadFileAcceptsValidUtf8Catalog() throws Exception {
        Path file = tempDir.resolve("catalog.json");
        Files.writeString(file, arrayOf(2), StandardCharsets.UTF_8);
        List<ModelItemHint> loaded = WorkerItemCatalog.loadFile(file);
        assertEquals(2, loaded.size());
        assertEquals("fugu_raid:item1", loaded.get(1).id());
    }

    @Test
    void loadFileFailuresAreFixedAndEchoNeitherPathNorContent() throws Exception {
        String marker = "no-such-catalog-file-xyz.json";
        IllegalArgumentException missing = assertInvalid(() -> WorkerItemCatalog.loadFile(tempDir.resolve(marker)));
        assertFalse(missing.getMessage().contains(marker), "path must not be echoed");
        assertInvalid(() -> WorkerItemCatalog.loadFile(null));

        Path badUtf8 = tempDir.resolve("bad-utf8.json");
        Files.write(badUtf8, new byte[] {(byte) 0xFF, (byte) 0xFE, '[', ']'});
        assertInvalid(() -> WorkerItemCatalog.loadFile(badUtf8));

        Path badJson = tempDir.resolve("bad.json");
        Files.writeString(badJson, "[{\"id\":\"MARKER-CONTENT\",\"name\":\"X\",\"colorRgb\":1,\"extra\":2}]",
                StandardCharsets.UTF_8);
        IllegalArgumentException ex = assertInvalid(() -> WorkerItemCatalog.loadFile(badJson));
        assertFalse(ex.getMessage().contains("MARKER-CONTENT"), "content must not be echoed");

        Path oversized = tempDir.resolve("oversized.json");
        byte[] big = new byte[WorkerItemCatalog.MAX_FILE_BYTES + 1];
        java.util.Arrays.fill(big, (byte) ' ');
        big[0] = '[';
        big[big.length - 1] = ']';
        Files.write(oversized, big);
        assertInvalid(() -> WorkerItemCatalog.loadFile(oversized));
    }
}
