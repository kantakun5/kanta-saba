package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShopStoreTest {
    @TempDir Path temp;

    @Test
    void brokenShopsSectionBecomesReadOnlyAndIsNeverOverwritten() throws Exception {
        Path main = temp.resolve("shops.yml");
        String broken = "shops: broken\n";
        Files.writeString(main, broken, StandardCharsets.UTF_8);

        ShopStore store = new ShopStore(main.toFile(), Logger.getLogger("ShopStoreTest"));
        store.load();

        assertTrue(store.readOnly());
        assertFalse(store.save());
        assertEquals(broken, Files.readString(main, StandardCharsets.UTF_8));
    }

    @Test
    void brokenMainRecoversFromValidBackup() throws Exception {
        Path main = temp.resolve("shops.yml");
        Path backup = temp.resolve("shops.yml.bak");
        Files.writeString(main, "shops: broken\n", StandardCharsets.UTF_8);
        Files.writeString(backup, "{}\n", StandardCharsets.UTF_8);

        ShopStore store = new ShopStore(main.toFile(), Logger.getLogger("ShopStoreTest"));
        store.load();

        assertFalse(store.readOnly());
        assertTrue(store.all().isEmpty());
        try (var files = Files.list(temp)) {
            assertTrue(
                    files.anyMatch(path -> path.getFileName().toString().startsWith("shops.yml.corrupt-")),
                    "corrupt main should be preserved for diagnosis");
        }
    }

    @Test
    void missingMainLoadsValidBackup() throws Exception {
        Path backup = temp.resolve("shops.yml.bak");
        Files.writeString(backup, "{}\n", StandardCharsets.UTF_8);

        ShopStore store =
                new ShopStore(
                        temp.resolve("shops.yml").toFile(), Logger.getLogger("ShopStoreTest"));
        store.load();

        assertFalse(store.readOnly());
        assertTrue(store.all().isEmpty());
    }

    @Test
    void emptyShopsMappingIsAValidEmptyStore() throws Exception {
        Path main = temp.resolve("shops.yml");
        Files.writeString(main, "shops: {}\n", StandardCharsets.UTF_8);

        ShopStore store = new ShopStore(main.toFile(), Logger.getLogger("ShopStoreTest"));
        store.load();

        assertFalse(store.readOnly());
        assertTrue(store.all().isEmpty());
    }

    @Test
    void emptyStoreSaveWritesReloadableNonEmptyYaml() throws Exception {
        Path main = temp.resolve("shops.yml");

        ShopStore store = new ShopStore(main.toFile(), Logger.getLogger("ShopStoreTest"));
        store.load();

        assertFalse(store.readOnly());
        assertTrue(store.all().isEmpty());
        assertTrue(store.save());
        assertTrue(Files.size(main) > 0, "empty store must not be saved as a 0-byte file");

        ShopStore reloaded = new ShopStore(main.toFile(), Logger.getLogger("ShopStoreTest"));
        reloaded.load();

        assertFalse(reloaded.readOnly());
        assertTrue(reloaded.isReady());
        assertTrue(reloaded.all().isEmpty());
    }

    @Test
    void zeroByteFileBecomesReadOnlyAndIsNotOverwritten() throws Exception {
        Path main = temp.resolve("shops.yml");
        Files.write(main, new byte[0]);

        ShopStore store = new ShopStore(main.toFile(), Logger.getLogger("ShopStoreTest"));
        store.load();

        assertTrue(store.readOnly());
        assertEquals(0L, Files.size(main));
    }

    @Test
    void syntaxBrokenYamlIsDetectedAndRecoversFromBackup() throws Exception {
        Path main = temp.resolve("shops.yml");
        Path backup = temp.resolve("shops.yml.bak");
        Files.writeString(main, "shops:\n  bad: [unclosed\n", StandardCharsets.UTF_8);
        Files.writeString(backup, "shops: {}\n", StandardCharsets.UTF_8);

        ShopStore store = new ShopStore(main.toFile(), Logger.getLogger("ShopStoreTest"));
        store.load();

        assertFalse(store.readOnly());
        assertTrue(store.all().isEmpty());
        try (var files = Files.list(temp)) {
            assertTrue(
                    files.anyMatch(path -> path.getFileName().toString().startsWith("shops.yml.corrupt-")),
                    "syntax-corrupt main should be preserved for diagnosis");
        }
    }

    @Test
    void syntaxBrokenMainAndBrokenBackupBecomeReadOnlyWithoutOverwritingEither() throws Exception {
        Path main = temp.resolve("shops.yml");
        Path backup = temp.resolve("shops.yml.bak");
        String brokenMain = "shops:\n  bad: [unclosed\n";
        String brokenBak = "shops:\n  also_bad: [unclosed\n";
        Files.writeString(main, brokenMain, StandardCharsets.UTF_8);
        Files.writeString(backup, brokenBak, StandardCharsets.UTF_8);

        ShopStore store = new ShopStore(main.toFile(), Logger.getLogger("ShopStoreTest"));
        store.load();

        assertTrue(store.readOnly());
        assertFalse(store.save());
        assertEquals(brokenMain, Files.readString(main, StandardCharsets.UTF_8));
        assertEquals(brokenBak, Files.readString(backup, StandardCharsets.UTF_8));
    }

    @Test
    void missingMainWithBrokenBackupBecomesReadOnlyWithoutOverwritingBackup() throws Exception {
        Path main = temp.resolve("shops.yml");
        Path backup = temp.resolve("shops.yml.bak");
        String brokenBak = "shops:\n  bad: [unclosed\n";
        Files.writeString(backup, brokenBak, StandardCharsets.UTF_8);

        ShopStore store = new ShopStore(main.toFile(), Logger.getLogger("ShopStoreTest"));
        store.load();

        assertTrue(store.readOnly());
        assertFalse(store.save());
        assertFalse(Files.exists(main));
        assertEquals(brokenBak, Files.readString(backup, StandardCharsets.UTF_8));
    }

    @Test
    void emptyStoreSaveReloadsAsEmptyAndWritable() throws Exception {
        Path main = temp.resolve("shops.yml");

        ShopStore store = new ShopStore(main.toFile(), Logger.getLogger("ShopStoreTest"));
        store.load();

        assertFalse(store.readOnly());
        assertTrue(store.all().isEmpty());
        assertTrue(store.save());
        assertTrue(Files.size(main) > 0, "saved empty store must not be a zero-byte file");

        ShopStore reloaded = new ShopStore(main.toFile(), Logger.getLogger("ShopStoreTest"));
        reloaded.load();

        assertFalse(reloaded.readOnly());
        assertTrue(reloaded.all().isEmpty());
    }

    @Test
    void removingLastShopAndSavingEmptyStoreReloadsAsEmptyAndWritable() throws Exception {
        Path main = temp.resolve("shops.yml");
        ShopStore store = new ShopStore(main.toFile(), Logger.getLogger("ShopStoreTest"));
        store.load();

        UUID shopId = UUID.randomUUID();
        ShopRecord record =
                new ShopRecord(
                        shopId,
                        UUID.randomUUID(),
                        "Owner",
                        "world",
                        10,
                        64,
                        20,
                        10,
                        64,
                        19,
                        null,
                        100L,
                        ShopMode.SELL,
                        PricingMode.MANUAL,
                        null,
                        null,
                        false,
                        0);
        store.indexForTest(record);
        assertTrue(store.save());
        assertEquals(1, store.all().size());

        assertTrue(store.remove(shopId));
        assertTrue(store.all().isEmpty());
        assertTrue(Files.size(main) > 0, "saved empty store must not be a zero-byte file");

        ShopStore reloaded = new ShopStore(main.toFile(), Logger.getLogger("ShopStoreTest"));
        reloaded.load();

        assertFalse(reloaded.readOnly());
        assertTrue(reloaded.all().isEmpty());
    }
}
