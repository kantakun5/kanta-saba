package dev.fugu.companion.fabric.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HubPinStoreTest {

    @Test
    void savesAtomicallyAndReloadsOrderedValidPins(@TempDir Path tempDir) throws Exception {
        Path file = HubPinStore.configFile(tempDir);
        List<String> input = new ArrayList<>();
        input.add("shop");
        input.add("/evil_command");
        input.add("bag");
        input.add("shop");
        input.add("UPPER_CASE");
        for (int i = 0; i < 25; i++) {
            input.add("entry_" + i);
        }

        HubPinStore.save(file, input, true);
        assertTrue(Files.isRegularFile(file));

        // Verify no stray .tmp files remain
        try (var stream = Files.list(file.getParent())) {
            long tmpCount = stream.filter(p -> p.getFileName().toString().endsWith(".tmp")).count();
            assertEquals(0L, tmpCount);
        }

        HubPinStore.PinConfig loaded = HubPinStore.load(file);
        assertTrue(loaded.customized());
        assertEquals(HubPinStore.MAX_PINS, loaded.pinnedIds().size());
        assertEquals("shop", loaded.pinnedIds().get(0));
        assertEquals("bag", loaded.pinnedIds().get(1));
        assertFalse(loaded.pinnedIds().contains("/evil_command"));
        assertFalse(loaded.pinnedIds().contains("UPPER_CASE"));
    }

    @Test
    void toleratesMissingAndCorruptFilesWithoutThrowing(@TempDir Path tempDir) throws Exception {
        Path missing = HubPinStore.configFile(tempDir);
        HubPinStore.PinConfig empty = HubPinStore.load(missing);
        assertFalse(empty.customized());
        assertTrue(empty.pinnedIds().isEmpty());

        Files.createDirectories(missing.getParent());
        Files.writeString(missing, "\\uZZZZ_corrupt_properties\n=broken", StandardCharsets.UTF_8);
        HubPinStore.PinConfig corrupt = HubPinStore.load(missing);
        assertFalse(corrupt.customized());
        assertTrue(corrupt.pinnedIds().isEmpty());
    }
}
