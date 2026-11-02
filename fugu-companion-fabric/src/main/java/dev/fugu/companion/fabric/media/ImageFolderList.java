package dev.fugu.companion.fabric.media;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Properties;
import java.util.function.Predicate;
import java.util.concurrent.TimeUnit;

/**
 * Image files in local folders for the in-game picker. Paths stay on this machine.
 * The list is the folder itself, newest first, and never walks into child folders.
 */
public final class ImageFolderList {
    public static final String TOO_LARGE = "画像が大きすぎます（上限 2MB）";
    public static final String INPUT_TOO_LARGE = "画像が大きすぎます（圧縮上限 25MB）";
    /** Newest files kept from one folder. The list never walks into child folders. */
    public static final int MAX_LISTED = 500;
    static final long LIST_BUDGET_NANOS = TimeUnit.SECONDS.toNanos(2);
    /** Win32 FILE_ATTRIBUTE_OFFLINE. OneDrive cloud-only files set this. */
    static final int FILE_ATTRIBUTE_OFFLINE = 0x1000;
    /** Win32 FILE_ATTRIBUTE_RECALL_ON_OPEN. */
    static final int FILE_ATTRIBUTE_RECALL_ON_OPEN = 0x00040000;
    /** Win32 FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS. */
    static final int FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS = 0x00400000;
    private static final String DOWNLOADS =
            "{374DE290-123F-4565-9164-39C4925E467B}";
    private static final DateTimeFormatter DATE_LOCAL =
            DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm", Locale.ROOT).withZone(ZoneId.systemDefault());

    public record Folder(String id, String label, Path directory) {}

    public record Entry(Path path, String name, long size, long modifiedMillis) {}

    public record Listing(List<Entry> entries, boolean missing, boolean truncated) {
        public Listing {
            entries = entries == null ? List.of() : List.copyOf(entries);
        }

        public Listing(List<Entry> entries, boolean missing) {
            this(entries, missing, false);
        }
    }

    /** Pictures, downloads, desktop, and the screenshots directory. */
    public record Roots(Path pictures, Path downloads, Path desktop, Path screenshots) {}

    private ImageFolderList() {}

    public static List<Folder> load(Path gameDirectory) {
        Path minecraft = gameDirectory == null ? Path.of(".") : gameDirectory;
        Map<String, String> shell = parseShellOutput(readShellFolders());
        return resolve(
                readConfigured(minecraft),
                defaultRoots(
                        userHome(),
                        minecraft,
                        pathOrNull(shell.get("My Pictures")),
                        pathOrNull(shell.get(DOWNLOADS)),
                        pathOrNull(shell.get("Desktop"))));
    }

    public static String readConfigured(Path gameDirectory) {
        if (gameDirectory == null) {
            return "";
        }
        Path cfg = gameDirectory.resolve("config").resolve("fugu-companion").resolve("media.properties");
        if (!Files.isRegularFile(cfg)) {
            return "";
        }
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(cfg)) {
            properties.load(in);
        } catch (IOException ex) {
            return "";
        }
        String value = properties.getProperty("imageFolders");
        return value == null ? "" : value;
    }

    public static List<Folder> resolve(String configured, Roots roots) {
        Roots safe = roots == null ? new Roots(null, null, null, null) : roots;
        List<String> tokens = tokens(configured);
        if (tokens.isEmpty()) {
            tokens = List.of("pictures", "downloads", "desktop", "screenshots");
        }
        List<Folder> folders = new ArrayList<>();
        List<Path> seen = new ArrayList<>();
        for (String token : tokens) {
            Folder folder = folderFor(token, safe);
            if (folder == null || folder.directory() == null) {
                continue;
            }
            Path key;
            try {
                key = folder.directory().toAbsolutePath().normalize();
            } catch (InvalidPathException ex) {
                continue;
            }
            if (contains(seen, key)) {
                continue;
            }
            seen.add(key);
            folders.add(new Folder(folder.id(), folder.label(), key));
        }
        return List.copyOf(folders);
    }

    public static Roots defaultRoots(
            Path home, Path minecraftDir, Path picturesReg, Path downloadsReg, Path desktopReg) {
        Path base = home == null ? Path.of(".") : home;
        Path minecraft = minecraftDir == null ? Path.of(".") : minecraftDir;
        return new Roots(
                firstExisting(
                        picturesReg,
                        base.resolve("Pictures"),
                        base.resolve("OneDrive").resolve("Pictures"),
                        base.resolve("OneDrive").resolve("ピクチャ"),
                        base.resolve("ピクチャ")),
                firstExisting(
                        downloadsReg,
                        base.resolve("Downloads"),
                        base.resolve("OneDrive").resolve("Downloads"),
                        base.resolve("ダウンロード")),
                firstExisting(
                        desktopReg,
                        base.resolve("Desktop"),
                        base.resolve("OneDrive").resolve("Desktop"),
                        base.resolve("デスクトップ")),
                minecraft.resolve("screenshots"));
    }

    public static Listing list(Path directory) {
        return list(directory, MAX_LISTED, LIST_BUDGET_NANOS);
    }

    /**
     * Direct children only. Keeps the newest {@code maxEntries} images and stops when
     * {@code budgetNanos} elapses. Cloud-only files are skipped before their bytes are read.
     */
    static Listing list(Path directory, int maxEntries, long budgetNanos) {
        return list(directory, maxEntries, budgetNanos, ImageFolderList::cloudOnlyFile);
    }

    static Listing list(Path directory, int maxEntries, long budgetNanos, Predicate<Path> cloudOnly) {
        if (directory == null || !Files.isDirectory(directory)) {
            return new Listing(List.of(), true);
        }
        Predicate<Path> skipCloud = cloudOnly == null ? path -> false : cloudOnly;
        int limit = Math.max(1, maxEntries);
        long budget = Math.max(0L, budgetNanos);
        long started = System.nanoTime();
        Comparator<Entry> oldestFirst =
                Comparator.comparingLong(Entry::modifiedMillis)
                        .thenComparing(Entry::name, String.CASE_INSENSITIVE_ORDER);
        PriorityQueue<Entry> newest = new PriorityQueue<>(oldestFirst);
        boolean truncated = false;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path path : stream) {
                if (System.nanoTime() - started >= budget) {
                    truncated = true;
                    break;
                }
                Entry entry = readImage(path, skipCloud);
                if (entry == null) {
                    continue;
                }
                if (newest.size() < limit) {
                    newest.add(entry);
                    continue;
                }
                truncated = true;
                Entry oldest = newest.peek();
                if (oldest != null && oldestFirst.compare(oldest, entry) < 0) {
                    newest.poll();
                    newest.add(entry);
                }
            }
        } catch (IOException ex) {
            return new Listing(List.of(), false);
        }
        List<Entry> found = new ArrayList<>(newest);
        found.sort(
                Comparator.comparingLong(Entry::modifiedMillis)
                        .reversed()
                        .thenComparing(Entry::name, String.CASE_INSENSITIVE_ORDER));
        return new Listing(found, false, truncated);
    }

    /** True when the Win32 attribute bits mark a cloud-only or offline file. */
    public static boolean cloudOnlyAttributes(int attributes) {
        return (attributes & (FILE_ATTRIBUTE_OFFLINE | FILE_ATTRIBUTE_RECALL_ON_OPEN | FILE_ATTRIBUTE_RECALL_ON_DATA_ACCESS))
                != 0;
    }

    /** True when Windows reports the file as cloud-only. A missing attribute view is not cloud-only. */
    public static boolean cloudOnlyFile(Path path) {
        if (path == null) {
            return false;
        }
        try {
            Object raw = Files.getAttribute(path, "dos:attributes", LinkOption.NOFOLLOW_LINKS);
            return raw instanceof Integer bits && cloudOnlyAttributes(bits);
        } catch (Exception ex) {
            return false;
        }
    }

    private static Entry readImage(Path path, Predicate<Path> cloudOnly) {
        String name = path.getFileName() == null ? "" : path.getFileName().toString();
        if (!isImageName(name) || cloudOnly.test(path)) {
            return null;
        }
        try {
            BasicFileAttributes attrs =
                    Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile()) {
                return null;
            }
            return new Entry(path, name, attrs.size(), attrs.lastModifiedTime().toMillis());
        } catch (IOException ex) {
            return null;
        }
    }

    public static boolean isImageName(String name) {
        String ext = extension(name);
        return ext != null
                && (ext.equals("png")
                        || ext.equals("jpg")
                        || ext.equals("jpeg")
                        || ext.equals("gif")
                        || ext.equals("webp"));
    }

    /** Same gate as the gateway's final upload limit: empty or over 2 MiB. */
    public static String sizeProblem(long size) {
        if (size <= 0 || size > ImageFileCheck.MAX_BYTES) {
            return TOO_LARGE;
        }
        return null;
    }

    /** Picker gate: larger still images are allowed because the client compresses them. */
    public static String inputSizeProblem(long size) {
        if (size <= 0 || size > ImageCompress.MAX_INPUT_BYTES) {
            return INPUT_TOO_LARGE;
        }
        return null;
    }

    public static boolean needsCompression(long size) {
        return size > ImageFileCheck.MAX_BYTES;
    }

    public static String formatSize(long bytes) {
        if (bytes < 0) {
            bytes = 0;
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024L) {
            return (bytes / 1024) + " KB";
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    public static String formatDate(long epochMillis) {
        return DATE_LOCAL.format(Instant.ofEpochMilli(epochMillis));
    }

    public static String formatDate(long epochMillis, ZoneId zone) {
        ZoneId id = zone == null ? ZoneOffset.UTC : zone;
        return DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm", Locale.ROOT)
                .withZone(id)
                .format(Instant.ofEpochMilli(epochMillis));
    }

    public static String shortLabel(String label) {
        if (label == null || label.isBlank()) {
            return "フォルダ";
        }
        int count = label.codePointCount(0, label.length());
        if (count <= 12) {
            return label;
        }
        return label.substring(0, label.offsetByCodePoints(0, 11)) + "…";
    }

    static Map<String, String> parseShellOutput(String output) {
        Map<String, String> map = new LinkedHashMap<>();
        if (output == null || output.isBlank()) {
            return map;
        }
        for (String line : output.split("\\R")) {
            String[] parts = splitRegLine(line);
            if (parts == null) {
                continue;
            }
            map.put(parts[0], expandEnv(parts[1]));
        }
        return map;
    }

    static String expandEnv(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < raw.length()) {
            int start = raw.indexOf('%', i);
            if (start < 0 || start + 1 >= raw.length()) {
                out.append(raw, i, raw.length());
                break;
            }
            int end = raw.indexOf('%', start + 1);
            if (end < 0) {
                out.append(raw, i, raw.length());
                break;
            }
            out.append(raw, i, start);
            String name = raw.substring(start + 1, end);
            String value = System.getenv(name);
            out.append(value == null ? raw.substring(start, end + 1) : value);
            i = end + 1;
        }
        return out.toString();
    }

    static Path firstExisting(Path... candidates) {
        Path fallback = null;
        if (candidates == null) {
            return null;
        }
        for (Path candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            if (fallback == null) {
                fallback = candidate;
            }
            try {
                if (Files.isDirectory(candidate)) {
                    return candidate;
                }
            } catch (SecurityException ignored) {
                // try the next candidate
            }
        }
        return fallback;
    }

    private static List<String> tokens(String configured) {
        if (configured == null || configured.isBlank()) {
            return List.of();
        }
        String[] parts = configured.split("[;\\n\\r]+");
        List<String> out = new ArrayList<>();
        for (String part : parts) {
            // trim() drops code points <= space, including NUL, so reject those first.
            if (invalidToken(part)) {
                continue;
            }
            String trimmed = part.trim();
            if (!trimmed.isEmpty() && !invalidToken(trimmed)) {
                out.add(trimmed);
            }
        }
        return out;
    }

    private static Folder folderFor(String token, Roots roots) {
        String key = token.trim();
        String lower = key.toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "pictures", "picture", "ピクチャ" -> new Folder("pictures", "ピクチャ", roots.pictures());
            case "downloads", "download", "ダウンロード" ->
                    new Folder("downloads", "ダウンロード", roots.downloads());
            case "desktop", "デスクトップ" -> new Folder("desktop", "デスクトップ", roots.desktop());
            case "screenshots", "screenshot", "スクリーンショット", "スクショ" ->
                    new Folder("screenshots", "スクリーンショット", roots.screenshots());
            default -> invalidToken(key) ? null : custom(key);
        };
    }

    private static boolean invalidToken(String token) {
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c < ' ' || c == '*' || c == '?' || c == '"' || c == '<' || c == '>' || c == '|') {
                return true;
            }
        }
        return false;
    }

    private static Folder custom(String token) {
        try {
            Path path = Path.of(token);
            String name = path.getFileName() == null ? token : path.getFileName().toString();
            return new Folder("path", shortLabel(name), path);
        } catch (InvalidPathException ex) {
            return null;
        }
    }

    private static boolean contains(List<Path> seen, Path key) {
        for (Path path : seen) {
            if (path.equals(key)) {
                return true;
            }
        }
        return false;
    }

    private static String extension(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        String file = slash >= 0 ? name.substring(slash + 1) : name;
        int dot = file.lastIndexOf('.');
        if (dot < 0 || dot == file.length() - 1) {
            return null;
        }
        return file.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static Path userHome() {
        String home = System.getProperty("user.home");
        if (home == null || home.isBlank()) {
            return Path.of(".");
        }
        try {
            return Path.of(home);
        } catch (InvalidPathException ex) {
            return Path.of(".");
        }
    }

    private static Path pathOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Path.of(raw);
        } catch (InvalidPathException ex) {
            return null;
        }
    }

    private static String readShellFolders() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            return "";
        }
        Process process = null;
        try {
            process =
                    new ProcessBuilder(
                                    "reg",
                                    "query",
                                    "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\User Shell Folders")
                            .redirectErrorStream(true)
                            .start();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            Process running = process;
            Thread reader =
                    new Thread(
                            () -> {
                                try (InputStream in = running.getInputStream()) {
                                    in.transferTo(buf);
                                } catch (IOException ignored) {
                                    // the query timed out
                                }
                            },
                            "fugu-shell-folders");
            reader.setDaemon(true);
            reader.start();
            if (!process.waitFor(800, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                reader.join(200);
                return "";
            }
            reader.join(200);
            return buf.toString(Charset.defaultCharset());
        } catch (Exception ex) {
            if (process != null) {
                process.destroyForcibly();
            }
            return "";
        }
    }

    private static String[] splitRegLine(String line) {
        if (line == null) {
            return null;
        }
        int expand = line.indexOf("REG_EXPAND_SZ");
        int sz = line.indexOf("REG_SZ");
        int marker;
        String type;
        if (expand >= 0 && (sz < 0 || expand <= sz)) {
            marker = expand;
            type = "REG_EXPAND_SZ";
        } else if (sz >= 0) {
            marker = sz;
            type = "REG_SZ";
        } else {
            return null;
        }
        String name = line.substring(0, marker).trim();
        String path = line.substring(marker + type.length()).trim();
        if (name.isEmpty() || path.isEmpty()) {
            return null;
        }
        return new String[] {name, path};
    }
}
