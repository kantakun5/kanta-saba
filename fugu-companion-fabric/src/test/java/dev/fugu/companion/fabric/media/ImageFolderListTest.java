package dev.fugu.companion.fabric.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ImageFolderListTest {
    @TempDir Path temp;

    @Test
    void listsImagesNewestFirstAndSkipsOtherFiles() throws Exception {
        Path dir = Files.createDirectory(temp.resolve("pics"));
        write(dir.resolve("Photo.PNG"), 5_000);
        write(dir.resolve("a.webp"), 4_000);
        write(dir.resolve("c.jpeg"), 4_000);
        write(dir.resolve("d.jpg"), 3_000);
        write(dir.resolve("b.GIF"), 1_000);
        write(dir.resolve("notes.txt"), 9_000);
        write(dir.resolve("e.EXE"), 9_000);
        Files.createDirectory(dir.resolve("folder.png"));
        Path nested = Files.createDirectory(dir.resolve("nested"));
        write(nested.resolve("inside.png"), 9_000);

        ImageFolderList.Listing listing = ImageFolderList.list(dir);
        assertFalse(listing.missing());
        assertEquals(
                List.of("Photo.PNG", "a.webp", "c.jpeg", "d.jpg", "b.GIF"),
                listing.entries().stream().map(ImageFolderList.Entry::name).toList());
        assertEquals(5_000L, listing.entries().get(0).modifiedMillis());
        assertTrue(ImageFolderList.list(dir.resolve("missing")).missing());
        assertTrue(ImageFolderList.list(null).missing());
    }

    @Test
    void imageNamesAreTheUploadExtensions() {
        assertTrue(ImageFolderList.isImageName("a.PNG"));
        assertTrue(ImageFolderList.isImageName("a.jpeg"));
        assertTrue(ImageFolderList.isImageName("a.jpg"));
        assertTrue(ImageFolderList.isImageName("a.gif"));
        assertTrue(ImageFolderList.isImageName("a.webp"));
        assertTrue(ImageFolderList.isImageName(".webp"));
        assertFalse(ImageFolderList.isImageName("a.png.txt"));
        assertFalse(ImageFolderList.isImageName("a"));
        assertFalse(ImageFolderList.isImageName("a.exe"));
        assertFalse(ImageFolderList.isImageName(null));
    }

    @Test
    void sizeGateMatchesTheTwoMegabyteUploadLimit() {
        assertNull(ImageFolderList.sizeProblem(ImageFileCheck.MAX_BYTES));
        assertNull(ImageFolderList.sizeProblem(1));
        assertEquals(ImageFolderList.TOO_LARGE, ImageFolderList.sizeProblem(ImageFileCheck.MAX_BYTES + 1));
        assertEquals(ImageFolderList.TOO_LARGE, ImageFolderList.sizeProblem(0));
        assertEquals(ImageFolderList.TOO_LARGE, ImageFolderList.sizeProblem(-1));
        assertNull(ImageFolderList.inputSizeProblem(ImageCompress.MAX_INPUT_BYTES));
        assertEquals(
                ImageFolderList.INPUT_TOO_LARGE,
                ImageFolderList.inputSizeProblem(ImageCompress.MAX_INPUT_BYTES + 1));
        assertTrue(ImageFolderList.needsCompression(ImageFileCheck.MAX_BYTES + 1));
        assertFalse(ImageFolderList.needsCompression(ImageFileCheck.MAX_BYTES));
        assertEquals("0 B", ImageFolderList.formatSize(0));
        assertEquals("1023 B", ImageFolderList.formatSize(1023));
        assertEquals("1 KB", ImageFolderList.formatSize(1024));
        assertEquals("2.0 MB", ImageFolderList.formatSize(2L * 1024L * 1024L));
        assertEquals("1970/01/01 00:00", ImageFolderList.formatDate(0, ZoneOffset.UTC));
        assertEquals("フォルダ", ImageFolderList.shortLabel("  "));
        assertEquals("あいうえおかきくけこさ…", ImageFolderList.shortLabel("あいうえおかきくけこさしす"));
    }

    @Test
    void defaultsAndConfigChooseFoldersInOrder() throws Exception {
        Path home = Files.createDirectory(temp.resolve("home"));
        Path minecraft = Files.createDirectory(temp.resolve("mc"));
        Path oneDrivePictures = Files.createDirectories(home.resolve("OneDrive").resolve("Pictures"));
        Path registryPictures = Files.createDirectories(home.resolve("from-reg"));
        ImageFolderList.Roots fallback =
                ImageFolderList.defaultRoots(home, minecraft, null, null, null);
        assertEquals(oneDrivePictures, fallback.pictures());
        assertEquals(home.resolve("Downloads"), fallback.downloads());
        assertEquals(home.resolve("Desktop"), fallback.desktop());
        assertEquals(minecraft.resolve("screenshots"), fallback.screenshots());

        ImageFolderList.Roots roots =
                ImageFolderList.defaultRoots(home, minecraft, registryPictures, null, null);
        assertEquals(registryPictures, roots.pictures());

        List<ImageFolderList.Folder> defaults = ImageFolderList.resolve("  ", roots);
        assertEquals(
                List.of("ピクチャ", "ダウンロード", "デスクトップ", "スクリーンショット"),
                defaults.stream().map(ImageFolderList.Folder::label).toList());

        Path art = Files.createDirectory(temp.resolve("art"));
        String configured = " desktop ; " + art.toString().replace('\\', '/') + " ; desktop ";
        List<ImageFolderList.Folder> custom = ImageFolderList.resolve(configured, roots);
        assertEquals(2, custom.size());
        assertEquals("デスクトップ", custom.get(0).label());
        assertEquals(art.toAbsolutePath().normalize(), custom.get(1).directory());
        assertEquals(1, ImageFolderList.resolve("desktop;\u0000bad", roots).size());
    }

    @Test
    void propertiesKeyOverridesTheDefaultFolders() throws Exception {
        Path minecraft = Files.createDirectory(temp.resolve("game"));
        Path art = Files.createDirectory(temp.resolve("only-art"));
        Path cfg = Files.createDirectories(minecraft.resolve("config").resolve("fugu-companion"));
        Files.writeString(
                cfg.resolve("media.properties"),
                "imageFolders=" + art.toString().replace('\\', '/') + "\n");
        assertEquals("", ImageFolderList.readConfigured(minecraft.resolve("missing")));
        List<ImageFolderList.Folder> folders = ImageFolderList.load(minecraft);
        assertEquals(1, folders.size());
        assertEquals(art.toAbsolutePath().normalize(), folders.get(0).directory());
    }

    @Test
    void listKeepsTheNewestEntriesAndStopsOnAZeroBudget() throws Exception {
        Path dir = Files.createDirectory(temp.resolve("many"));
        for (int i = 0; i < 6; i++) {
            write(dir.resolve("p" + i + ".png"), 1_000L + i);
        }
        ImageFolderList.Listing capped = ImageFolderList.list(dir, 3, ImageFolderList.LIST_BUDGET_NANOS);
        assertTrue(capped.truncated());
        assertFalse(capped.missing());
        assertEquals(List.of("p5.png", "p4.png", "p3.png"), capped.entries().stream().map(ImageFolderList.Entry::name).toList());

        write(dir.resolve("late.png"), 9_000L);
        ImageFolderList.Listing stopped = ImageFolderList.list(dir, 500, 0);
        assertTrue(stopped.truncated());
        assertTrue(stopped.entries().isEmpty());
        assertEquals(500, ImageFolderList.MAX_LISTED);
    }

    @Test
    void cloudOnlyBitsSkipOfflineFiles() throws Exception {
        assertFalse(ImageFolderList.cloudOnlyAttributes(0));
        assertFalse(ImageFolderList.cloudOnlyAttributes(0x20));
        assertTrue(ImageFolderList.cloudOnlyAttributes(ImageFolderList.FILE_ATTRIBUTE_OFFLINE));
        assertTrue(ImageFolderList.cloudOnlyAttributes(ImageFolderList.FILE_ATTRIBUTE_RECALL_ON_OPEN));
        assertTrue(ImageFolderList.cloudOnlyAttributes(ImageFolderList.FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS));

        Path dir = Files.createDirectory(temp.resolve("cloud"));
        Path local = dir.resolve("local.png");
        Path remote = dir.resolve("remote.png");
        write(local, 2_000);
        write(remote, 3_000);
        Object raw = Files.getAttribute(local, "dos:attributes", java.nio.file.LinkOption.NOFOLLOW_LINKS);
        assertTrue(raw instanceof Integer);
        assertFalse(ImageFolderList.cloudOnlyAttributes((Integer) raw));
        assertFalse(ImageFolderList.cloudOnlyFile(local));
        assertFalse(ImageFolderList.cloudOnlyFile(null));
        ImageFolderList.Listing listing =
                ImageFolderList.list(
                        dir,
                        500,
                        ImageFolderList.LIST_BUDGET_NANOS,
                        path -> "remote.png".equals(path.getFileName().toString()));
        assertEquals(List.of("local.png"), listing.entries().stream().map(ImageFolderList.Entry::name).toList());
    }

    @Test
    void shellFolderLinesKeepThePath() {
        String sample =
                """
                    My Pictures    REG_EXPAND_SZ    C:/pics
                    Desktop    REG_SZ    C:/desk
                    {374DE290-123F-4565-9164-39C4925E467B}    REG_EXPAND_SZ    C:/down
                """;
        Map<String, String> map = ImageFolderList.parseShellOutput(sample);
        assertEquals("C:/pics", map.get("My Pictures"));
        assertEquals("C:/desk", map.get("Desktop"));
        assertEquals("C:/down", map.get("{374DE290-123F-4565-9164-39C4925E467B}"));
        assertEquals("C:/plain/Pictures", ImageFolderList.expandEnv("C:/plain/Pictures"));
        String home = System.getenv("USERPROFILE");
        if (home != null && !home.isBlank()) {
            assertEquals(home + "\\Pictures", ImageFolderList.expandEnv("%USERPROFILE%\\Pictures"));
        }
    }

    private static void write(Path path, long modified) throws Exception {
        Files.writeString(path, "x");
        Files.setLastModifiedTime(path, FileTime.fromMillis(modified));
    }
}
