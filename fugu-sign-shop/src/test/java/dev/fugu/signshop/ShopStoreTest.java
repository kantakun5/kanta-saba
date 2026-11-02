package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
    void zeroByteFileBecomesReadOnlyAndIsNotOverwritten() throws Exception {
        Path main = temp.resolve("shops.yml");
        Files.write(main, new byte[0]);

        ShopStore store = new ShopStore(main.toFile(), Logger.getLogger("ShopStoreTest"));
        store.load();

        assertTrue(store.readOnly());
        assertEquals(0L, Files.size(main));
    }
}
