package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.BlockGenEffort;
import dev.fugu.contracts.blocks.ModelItemHint;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-267: WorkerConfig effort resolution (CLI flags, inference, backwards compatibility). */
class WorkerConfigTest {
    private static final String SECRET = "test-secret-123456789";

    @TempDir Path tempDir;

    private WorkerConfig parseWith(String... extra) {
        List<String> args = new ArrayList<>(List.of(
                "--secret", SECRET,
                "--work-dir", tempDir.resolve("w-" + Integer.toHexString(List.of(extra).hashCode())).toString()));
        args.addAll(List.of(extra));
        return WorkerConfig.parse(args.toArray(new String[0]));
    }

    @Test
    void defaultsAreHeliumMedium() {
        WorkerConfig c = parseWith();
        assertEquals("gemini-helium-medium", c.aiModel());
        assertEquals(BlockGenEffort.MEDIUM, c.aiEffort());
        assertEquals(BlockGenEffort.MEDIUM, WorkerConfig.DEFAULT_AI_EFFORT);
        assertTrue(c.toString().contains("aiEffort=MEDIUM"), c.toString());
        assertFalse(c.toString().contains(SECRET), "toString must never print the secret");
    }

    @Test
    void effortOnlySelectsHeliumModel() {
        WorkerConfig high = parseWith("--ai-effort", "high");
        assertEquals("gemini-helium-high", high.aiModel());
        assertEquals(BlockGenEffort.HIGH, high.aiEffort());

        WorkerConfig xhigh = parseWith("--ai-effort", "xhigh");
        assertEquals("gemini-helium-xhigh", xhigh.aiModel());
        assertEquals(BlockGenEffort.XHIGH, xhigh.aiEffort());

        // CLI values are lowercased before parsing.
        WorkerConfig upper = parseWith("--ai-effort", "HIGH");
        assertEquals("gemini-helium-high", upper.aiModel());
        assertEquals(BlockGenEffort.HIGH, upper.aiEffort());
    }

    @Test
    void modelOnlyInfersHeliumEffortOrFallsBackToMedium() {
        WorkerConfig low = parseWith("--ai-model", "gemini-helium-low");
        assertEquals("gemini-helium-low", low.aiModel());
        assertEquals(BlockGenEffort.LOW, low.aiEffort());

        WorkerConfig custom = parseWith("--ai-model", "custom-model-x");
        assertEquals("custom-model-x", custom.aiModel());
        assertEquals(BlockGenEffort.MEDIUM, custom.aiEffort());
    }

    @Test
    void bothModelAndEffortMatchingHeliumAccepted() {
        WorkerConfig c = parseWith("--ai-model", "gemini-helium-high", "--ai-effort", "high");
        assertEquals("gemini-helium-high", c.aiModel());
        assertEquals(BlockGenEffort.HIGH, c.aiEffort());
    }

    @Test
    void bothModelAndEffortMismatchingHeliumRejectedWithoutEcho() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> parseWith("--ai-model", "gemini-helium-low", "--ai-effort", "high"));
        assertEquals("ai model and ai effort mismatch", ex.getMessage());
        assertFalse(ex.getMessage().contains("gemini-helium-low"));
        assertFalse(ex.getMessage().contains("high"));
    }

    @Test
    void customModelWithExplicitEffortAllowed() {
        WorkerConfig c = parseWith("--ai-model", "custom-model-x", "--ai-effort", "xhigh");
        assertEquals("custom-model-x", c.aiModel());
        assertEquals(BlockGenEffort.XHIGH, c.aiEffort());
    }

    @Test
    void unknownEffortRejectedWithoutEchoingInput() {
        String marker = "ultra-secret-marker";
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> parseWith("--ai-effort", marker));
        assertEquals("unknown ai effort", ex.getMessage());
        assertFalse(ex.getMessage().contains(marker));
        assertThrows(IllegalArgumentException.class, () -> parseWith("--ai-effort", "ULTRA"));
        assertThrows(IllegalArgumentException.class, () -> parseWith("--ai-effort", ""));
    }

    @Test
    void directConstructionNormalizesNullEffortFromModel() {
        URI url = URI.create("http://127.0.0.1:28895/v1");
        WorkerConfig helium = new WorkerConfig("127.0.0.1", 0, SECRET, url, "gemini-helium-high",
                tempDir.resolve("w-direct1"), false, false, null);
        assertEquals(BlockGenEffort.HIGH, helium.aiEffort());

        WorkerConfig custom = new WorkerConfig("127.0.0.1", 0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-direct2"), false, false, null);
        assertEquals(BlockGenEffort.MEDIUM, custom.aiEffort());

        WorkerConfig explicit = new WorkerConfig("127.0.0.1", 0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-direct3"), false, false, BlockGenEffort.XHIGH);
        assertEquals(BlockGenEffort.XHIGH, explicit.aiEffort());

        // Backwards-compatible overloads: 8-arg canonical, 7-arg create, 6-arg convenience.
        WorkerConfig old8 = new WorkerConfig("127.0.0.1", 0, SECRET, url, "gemini-helium-low",
                tempDir.resolve("w-direct4"), false, false);
        assertEquals(BlockGenEffort.LOW, old8.aiEffort());

        WorkerConfig viaCreate = WorkerConfig.create("127.0.0.1", 0, SECRET, url, "gemini-helium-high",
                tempDir.resolve("w-direct5"), false);
        assertEquals(BlockGenEffort.HIGH, viaCreate.aiEffort());

        WorkerConfig via6 = new WorkerConfig(0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-direct6"), false);
        assertEquals(BlockGenEffort.MEDIUM, via6.aiEffort());
        assertEquals(Path.of("127.0.0.1").toString(), via6.bindHost());
    }

    @Test
    void agLocalClientUsesConfigEffortAsDefault() {
        URI url = URI.create("http://127.0.0.1:28895/v1");
        WorkerConfig heliumMismatch = new WorkerConfig("127.0.0.1", 0, SECRET, url, "gemini-helium-medium",
                tempDir.resolve("w-ag1"), false, false, BlockGenEffort.HIGH);
        AgLocalChatClient heliumClient = new AgLocalChatClient(heliumMismatch);
        assertEquals(BlockGenEffort.HIGH, heliumClient.defaultEffort());
        assertEquals("gemini-helium-high", heliumClient.modelFor(null));
        assertEquals(Duration.ofMillis(180_000), heliumClient.budgetFor(null));
        assertEquals("gemini-helium-low", heliumClient.modelFor(BlockGenEffort.LOW));
        assertEquals(Duration.ofMillis(60_000), heliumClient.budgetFor(BlockGenEffort.LOW));

        WorkerConfig custom = new WorkerConfig("127.0.0.1", 0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-ag2"), false, false, BlockGenEffort.XHIGH);
        AgLocalChatClient customClient = new AgLocalChatClient(custom);
        assertEquals(BlockGenEffort.XHIGH, customClient.defaultEffort());
        assertEquals("custom-model-x", customClient.modelFor(null));
        assertEquals("custom-model-x", customClient.modelFor(BlockGenEffort.LOW));
        assertEquals(Duration.ofMillis(240_000), customClient.budgetFor(null));
        assertEquals(Duration.ofMillis(60_000), customClient.budgetFor(BlockGenEffort.LOW));
    }

    // ----- B-268: item catalog -----

    private static ModelItemHint hint(String id, String name) {
        return new ModelItemHint(id, name, 16711680);
    }

    @Test
    void constructorOverloadsStayCompatibleWithEmptyCatalog() {
        URI url = URI.create("http://127.0.0.1:28895/v1");
        // Old 9-arg (with effort).
        WorkerConfig old9 = new WorkerConfig("127.0.0.1", 0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-cat9"), false, false, BlockGenEffort.HIGH);
        assertEquals(BlockGenEffort.HIGH, old9.aiEffort());
        assertTrue(old9.itemCatalog().isEmpty());
        // Old 8/7/6-arg and create().
        assertTrue(new WorkerConfig("127.0.0.1", 0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-cat8"), false, false).itemCatalog().isEmpty());
        assertTrue(new WorkerConfig("127.0.0.1", 0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-cat7"), false).itemCatalog().isEmpty());
        assertTrue(new WorkerConfig(0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-cat6"), false).itemCatalog().isEmpty());
        assertTrue(WorkerConfig.create("127.0.0.1", 0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-cat-create"), false).itemCatalog().isEmpty());
        assertTrue(parseWith().itemCatalog().isEmpty(), "CLI default is an empty catalog");
        assertTrue(parseWith().toString().contains("itemCatalogSize=0"), parseWith().toString());
    }

    @Test
    void canonicalConstructorNormalizesAndValidatesCatalog() {
        URI url = URI.create("http://127.0.0.1:28895/v1");
        List<ModelItemHint> catalog = new ArrayList<>(List.of(hint("fugu_raid:ruby_orb", "Ruby Orb")));
        WorkerConfig config = new WorkerConfig("127.0.0.1", 0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-cat10"), false, false, null, catalog);
        assertEquals(catalog, config.itemCatalog());
        catalog.add(hint("fugu_raid:lens", "Abyssal Lens"));
        assertEquals(1, config.itemCatalog().size(), "catalog is defensively copied");
        assertThrows(UnsupportedOperationException.class,
                () -> config.itemCatalog().add(hint("fugu_raid:x", "X")));
        assertTrue(config.toString().contains("itemCatalogSize=1"), config.toString());
        assertFalse(config.toString().contains("Ruby Orb"), "names must not be printed");
        assertFalse(config.toString().contains("fugu_raid:ruby_orb"), "ids must not be printed");
        assertFalse(config.toString().contains(SECRET));

        WorkerConfig nullCatalog = new WorkerConfig("127.0.0.1", 0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-cat-null"), false, false, null, null);
        assertTrue(nullCatalog.itemCatalog().isEmpty(), "null catalog normalises to empty");

        List<ModelItemHint> withNull = new ArrayList<>();
        withNull.add(null);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> new WorkerConfig(
                "127.0.0.1", 0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-cat-badnull"), false, false, null, withNull));
        assertEquals("item catalog is invalid", ex.getMessage());
        assertThrows(IllegalArgumentException.class, () -> new WorkerConfig(
                "127.0.0.1", 0, SECRET, url, "custom-model-x", tempDir.resolve("w-cat-dup"), false, false, null,
                List.of(hint("fugu_raid:dup", "One"), hint("fugu_raid:dup", "Two"))));
        List<ModelItemHint> tooMany = new ArrayList<>();
        for (int i = 0; i < 33; i++) {
            tooMany.add(hint("fugu_raid:item" + i, "Item " + i));
        }
        assertThrows(IllegalArgumentException.class, () -> new WorkerConfig(
                "127.0.0.1", 0, SECRET, url, "custom-model-x", tempDir.resolve("w-cat-many"), false, false, null, tooMany));
    }

    @Test
    void cliItemCatalogFileLoadsEntries() throws Exception {
        Path file = tempDir.resolve("catalog-cli.json");
        Files.writeString(file,
                "[{\"id\":\"fugu_raid:ruby_orb\",\"name\":\"Ruby Orb\",\"colorRgb\":16711680},"
                        + "{\"id\":\"fugu_raid:lens\",\"name\":\"Abyssal Lens\",\"colorRgb\":10597059}]",
                StandardCharsets.UTF_8);
        WorkerConfig config = parseWith("--item-catalog-file", file.toString());
        assertEquals(2, config.itemCatalog().size());
        assertEquals("Ruby Orb", config.itemCatalog().get(0).name());
        assertTrue(config.toString().contains("itemCatalogSize=2"), config.toString());
        assertFalse(config.toString().contains("Ruby Orb"));
        assertFalse(config.toString().contains("Abyssal Lens"));
    }

    @Test
    void cliItemCatalogFileFailuresAreFixedAndEchoNothing() throws Exception {
        // Missing value.
        IllegalArgumentException noValue = assertThrows(IllegalArgumentException.class,
                () -> parseWith("--item-catalog-file"));
        assertEquals("--item-catalog-file requires a value", noValue.getMessage());

        // Missing file: fixed message, path not echoed.
        String markerPath = tempDir.resolve("missing-catalog-marker-xyz.json").toString();
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
                () -> parseWith("--item-catalog-file", markerPath));
        assertEquals("item catalog is invalid", missing.getMessage());
        assertFalse(missing.getMessage().contains("missing-catalog-marker-xyz"));

        // Invalid JSON content (unknown key with a marker name).
        Path bad = tempDir.resolve("catalog-bad.json");
        Files.writeString(bad,
                "[{\"id\":\"fugu_raid:x\",\"name\":\"MARKER-NAME-XYZ\",\"colorRgb\":1,\"extra\":1}]",
                StandardCharsets.UTF_8);
        IllegalArgumentException badEx = assertThrows(IllegalArgumentException.class,
                () -> parseWith("--item-catalog-file", bad.toString()));
        assertEquals("item catalog is invalid", badEx.getMessage());
        assertFalse(badEx.getMessage().contains("MARKER-NAME-XYZ"));
        assertFalse(badEx.getMessage().contains(bad.toString()));

        // Duplicate ids / 33 entries / invalid UTF-8.
        Path dup = tempDir.resolve("catalog-dup.json");
        Files.writeString(dup,
                "[{\"id\":\"fugu_raid:dup\",\"name\":\"One\",\"colorRgb\":1},"
                        + "{\"id\":\"fugu_raid:dup\",\"name\":\"Two\",\"colorRgb\":2}]",
                StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> parseWith("--item-catalog-file", dup.toString()));

        StringBuilder many = new StringBuilder("[");
        for (int i = 0; i < 33; i++) {
            if (i > 0) many.append(',');
            many.append("{\"id\":\"fugu_raid:item").append(i).append("\",\"name\":\"Item ")
                    .append(i).append("\",\"colorRgb\":1}");
        }
        Path manyFile = tempDir.resolve("catalog-many.json");
        Files.writeString(manyFile, many.append(']').toString(), StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> parseWith("--item-catalog-file", manyFile.toString()));

        Path badUtf8 = tempDir.resolve("catalog-utf8.json");
        Files.write(badUtf8, new byte[] {(byte) 0xC3, (byte) 0x28});
        assertThrows(IllegalArgumentException.class, () -> parseWith("--item-catalog-file", badUtf8.toString()));

        // Oversized file (>65536 bytes) is refused before parsing.
        Path oversized = tempDir.resolve("catalog-oversized.json");
        byte[] big = new byte[65_537];
        java.util.Arrays.fill(big, (byte) ' ');
        Files.write(oversized, big);
        assertThrows(IllegalArgumentException.class, () -> parseWith("--item-catalog-file", oversized.toString()));
    }

    @Test
    void agLocalClientFromConfigCarriesCliCatalog() {
        URI url = URI.create("http://127.0.0.1:28895/v1");
        WorkerConfig config = new WorkerConfig("127.0.0.1", 0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-ag-cat"), false, false, null,
                List.of(hint("fugu_raid:ruby_orb", "Ruby Orb")));
        AgLocalChatClient client = new AgLocalChatClient(config);
        assertEquals(config.itemCatalog(), client.defaultItemCatalog());
    }
}
