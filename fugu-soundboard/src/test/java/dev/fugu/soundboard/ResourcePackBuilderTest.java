package dev.fugu.soundboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResourcePackBuilderTest {
    @TempDir Path tmp;

    @Test
    void buildsPackWithSoundEventAndOgg() throws Exception {
        Path custom = tmp.resolve("custom");
        Files.createDirectories(custom);
        Files.write(custom.resolve("discord_1.ogg"), new byte[] {'O', 'g', 'g', 'S'});
        Files.writeString(
                custom.resolve("sounds.yml"),
                """
                sounds:
                  - id: discord_1
                    name: quack
                    description: Discord サウンドボード
                    file: discord_1.ogg
                """,
                StandardCharsets.UTF_8);

        CustomSoundCatalog catalog = CustomSoundCatalog.load(tmp, Logger.getLogger("test"));
        assertEquals(1, catalog.entries().size());

        byte[] pack = ResourcePackBuilder.build(catalog);
        Map<String, byte[]> entries = unzip(pack);
        assertTrue(entries.containsKey("pack.mcmeta"));
        assertTrue(entries.containsKey("assets/fugu_soundboard/sounds.json"));
        assertTrue(entries.containsKey("assets/fugu_soundboard/sounds/discord_1.ogg"));
        String meta = new String(entries.get("pack.mcmeta"), StandardCharsets.UTF_8);
        assertTrue(meta.contains("\"min_format\":88"));
        assertTrue(meta.contains("\"max_format\":88"));
        String sounds = new String(
                entries.get("assets/fugu_soundboard/sounds.json"), StandardCharsets.UTF_8);
        assertTrue(sounds.contains("\"discord_1\""));
        assertTrue(sounds.contains("\"fugu_soundboard:discord_1\""));
    }

    @Test
    void skipsInvalidAndMissingFiles() throws Exception {
        Path custom = tmp.resolve("custom");
        Files.createDirectories(custom);
        Files.write(custom.resolve("ok.ogg"), new byte[] {1});
        Files.writeString(
                custom.resolve("sounds.yml"),
                """
                sounds:
                  - id: ok
                    name: ok
                    file: ok.ogg
                  - id: bad/id
                    name: bad
                    file: ok.ogg
                  - id: missing
                    name: missing
                    file: missing.ogg
                  - id: ok
                    name: duplicate
                    file: ok.ogg
                """,
                StandardCharsets.UTF_8);

        CustomSoundCatalog catalog = CustomSoundCatalog.load(tmp, Logger.getLogger("test"));
        assertEquals(1, catalog.entries().size());
        assertEquals("fugu_soundboard:ok", catalog.entries().get(0).key());
    }

    private static Map<String, byte[]> unzip(byte[] bytes) throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries.put(entry.getName(), zip.readAllBytes());
            }
        }
        return entries;
    }
}
