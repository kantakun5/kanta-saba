package dev.fugu.chatai.knowledge;

import dev.fugu.chatai.ChatAiConfig;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Knowledge database facade (design section 4.7, additional-design section 6): bundled
 * {@code knowledge/*.md} by default; an external directory is used only with explicit
 * permission plus a separately version-pinned manifest fingerprint, size/link checks, and
 * fallback to the bundled snapshot (or empty) on any mismatch.
 *
 * <p>Bundled discovery protocol: {@code reload} first asks the opener for
 * {@code knowledge/index.txt} (one plain {@code .md} file name per line). When no index is
 * present it falls back to the canonical guide names of design section 4.7. The opener must
 * resolve {@code knowledge/<name>} paths (or return {@code null}/throw for absent names).
 *
 * <p>External adoption protocol: the directory must pass every check in one pass over the
 * exact bytes that are then decoded — the directory itself is not a symlink, a sibling anchor
 * file {@code <dirName>.manifest.sha256} holds the approved SHA-256 of {@code manifest.json},
 * every manifest entry (name/sha256/size) matches the file bytes, no symlinks, no path
 * escapes, no unlisted files, {@code .md} files only, single file &le; 256 KiB and total
 * &le; 1 MiB. Any failure discards the whole external set and adopts the bundled snapshot (or
 * empty). Adopted snapshots are immutable and swapped atomically.
 */
public final class KnowledgeBase {

    public static final long MAX_TOTAL_BYTES = 1_048_576L;
    public static final long MAX_SINGLE_FILE_BYTES = 262_144L;

    private static final long MAX_MANIFEST_BYTES = 65_536L;
    private static final String INDEX_RESOURCE = "knowledge/index.txt";
    private static final String MANIFEST_NAME = "manifest.json";
    private static final String ANCHOR_SUFFIX = ".manifest.sha256";
    private static final Pattern VERSION_PATTERN =
            Pattern.compile("\"version\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern ENTRY_PATTERN =
            Pattern.compile(
                    "\"name\"\\s*:\\s*\"([^\"]+)\"\\s*,\\s*\"sha256\"\\s*:\\s*\"([0-9a-fA-F]{64})\""
                            + "\\s*,\\s*\"size\"\\s*:\\s*(\\d+)");
    private static final Pattern SAFE_VERSION = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");

    /** Canonical bundled guides (design section 4.7), in file-name order. */
    private static final List<String> CANONICAL_BUNDLED_NAMES =
            List.of(
                    "01-basics.md",
                    "02-commands.md",
                    "03-life-jobs.md",
                    "04-combat.md",
                    "05-jobs.md",
                    "06-economy.md",
                    "07-cooking.md",
                    "08-fishing.md",
                    "09-raid.md",
                    "10-hunt.md",
                    "11-gacha-casino.md",
                    "12-market.md",
                    "13-jukebox.md",
                    "14-lounge.md",
                    "15-map.md",
                    "16-tv-blocks.md",
                    "17-qol.md",
                    "18-faq.md");

    private record Snapshot(List<KnowledgeDoc> docs, String adoptedVersion) {}

    private record ExternalLoad(List<KnowledgeDoc> docs, String version) {}

    private final ChatAiConfig.Knowledge knowledgeConfig;
    private volatile Snapshot current = new Snapshot(List.of(), "bundled:0");

    public KnowledgeBase(ChatAiConfig.Knowledge knowledgeConfig) {
        this.knowledgeConfig =
                knowledgeConfig == null ? ChatAiConfig.defaults().knowledge() : knowledgeConfig;
    }

    /**
     * (Re)loads the adopted snapshot. {@code bundledResourceOpener} resolves jar resources by
     * path (for example {@code knowledge/01-basics.md}); L2 implements manifest verification.
     */
    public void reload(Function<String, InputStream> bundledResourceOpener) {
        Optional<ExternalLoad> external = tryLoadExternal();
        Snapshot next;
        if (external.isPresent()) {
            next =
                    new Snapshot(
                            external.get().docs(),
                            "external:" + external.get().version() + ":" + external.get().docs().size());
        } else {
            List<KnowledgeDoc> bundled = loadBundled(bundledResourceOpener);
            next = new Snapshot(bundled, "bundled:" + bundled.size());
        }
        current = next;
    }

    /** All adopted docs in file-name order; numbering starts at 1. */
    public List<KnowledgeDoc> docs() {
        return current.docs();
    }

    public Optional<KnowledgeDoc> byNumber(int number) {
        for (KnowledgeDoc doc : current.docs()) {
            if (doc.number() == number) {
                return Optional.of(doc);
            }
        }
        return Optional.empty();
    }

    /** Top hits for {@code /ai docs <keyword>} and prompt injection (at most {@code limit}). */
    public List<KnowledgeDoc> search(String query, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        List<KnowledgeDoc> result = new ArrayList<>();
        for (KnowledgeSearch.ScoredDoc scored : KnowledgeSearch.searchDocs(current.docs(), query, limit)) {
            result.add(scored.doc());
        }
        return List.copyOf(result);
    }

    public int size() {
        return current.docs().size();
    }

    /** Adopted version/count summary safe for {@code /ai status}; never contains doc content. */
    public String adoptedVersion() {
        return current.adoptedVersion();
    }

    public ChatAiConfig.Knowledge knowledgeConfig() {
        return knowledgeConfig;
    }

    // ------------------------------------------------------------------
    // Bundled loading.
    // ------------------------------------------------------------------

    private List<KnowledgeDoc> loadBundled(Function<String, InputStream> opener) {
        if (opener == null) {
            return List.of();
        }
        List<String> names = bundledNames(opener);
        List<String> sorted = new ArrayList<>(new TreeSet<>(names));
        List<String> adoptedBodies = new ArrayList<>();
        List<String> adoptedNames = new ArrayList<>();
        long totalBytes = 0L;
        for (String name : sorted) {
            byte[] bytes;
            try (InputStream stream = opener.apply("knowledge/" + name)) {
                if (stream == null) {
                    continue;
                }
                bytes = readLimited(stream, (int) MAX_SINGLE_FILE_BYTES + 1);
            } catch (RuntimeException | IOException ignored) {
                continue;
            }
            if (bytes.length > MAX_SINGLE_FILE_BYTES || totalBytes + bytes.length > MAX_TOTAL_BYTES) {
                continue;
            }
            String body = decodeUtf8Strict(bytes);
            if (body == null) {
                continue;
            }
            totalBytes += bytes.length;
            adoptedNames.add(name);
            adoptedBodies.add(body);
        }
        return numberDocs(adoptedNames, adoptedBodies);
    }

    private List<String> bundledNames(Function<String, InputStream> opener) {
        try (InputStream stream = opener.apply(INDEX_RESOURCE)) {
            if (stream != null) {
                byte[] bytes = readLimited(stream, (int) MAX_MANIFEST_BYTES + 1);
                String text = decodeUtf8Strict(bytes);
                if (text != null) {
                    List<String> names = new ArrayList<>();
                    for (String line : text.split("\\R")) {
                        String name = line.trim();
                        if (name.isEmpty() || name.startsWith("#")) {
                            continue;
                        }
                        if (isPlainMarkdownName(name)) {
                            names.add(name);
                        }
                    }
                    if (!names.isEmpty()) {
                        return names;
                    }
                }
            }
        } catch (RuntimeException | IOException ignored) {
            // Fall through to the canonical names.
        }
        return CANONICAL_BUNDLED_NAMES;
    }

    // ------------------------------------------------------------------
    // External loading (all-or-nothing over the verified bytes).
    // ------------------------------------------------------------------

    private Optional<ExternalLoad> tryLoadExternal() {
        if (knowledgeConfig == null
                || !knowledgeConfig.allowExternalDir()
                || knowledgeConfig.dir() == null
                || knowledgeConfig.dir().isBlank()) {
            return Optional.empty();
        }
        try {
            return loadExternalVerified();
        } catch (RuntimeException | IOException ignored) {
            return Optional.empty();
        }
    }

    private Optional<ExternalLoad> loadExternalVerified() throws IOException {
        Path requested = Path.of(knowledgeConfig.dir());
        if (Files.isSymbolicLink(requested)) {
            return Optional.empty();
        }
        Path realDir = requested.toRealPath();
        if (!Files.isDirectory(realDir) || realDir.getParent() == null) {
            return Optional.empty();
        }
        Path anchor =
                realDir.getParent().resolve(realDir.getFileName().toString() + ANCHOR_SUFFIX);
        if (!Files.isRegularFile(anchor)
                || Files.isSymbolicLink(anchor)
                || Files.size(anchor) > 4096L) {
            return Optional.empty();
        }
        String expectedManifestSha = Files.readString(anchor, StandardCharsets.UTF_8).trim().toLowerCase(Locale.ROOT);
        if (!SHA256_HEX.matcher(expectedManifestSha).matches()) {
            return Optional.empty();
        }
        Path manifestPath = realDir.resolve(MANIFEST_NAME);
        if (!Files.isRegularFile(manifestPath) || Files.isSymbolicLink(manifestPath)) {
            return Optional.empty();
        }
        byte[] manifestBytes = Files.readAllBytes(manifestPath);
        if (manifestBytes.length > MAX_MANIFEST_BYTES
                || !sha256Hex(manifestBytes).equals(expectedManifestSha)) {
            return Optional.empty();
        }
        String manifestText = decodeUtf8Strict(manifestBytes);
        if (manifestText == null) {
            return Optional.empty();
        }
        Matcher versionMatcher = VERSION_PATTERN.matcher(manifestText);
        if (!versionMatcher.find() || !SAFE_VERSION.matcher(versionMatcher.group(1)).matches()) {
            return Optional.empty();
        }
        String version = versionMatcher.group(1);

        record Entry(String name, String sha256, long size) {}
        List<Entry> entries = new ArrayList<>();
        Matcher entryMatcher = ENTRY_PATTERN.matcher(manifestText);
        while (entryMatcher.find()) {
            long size;
            try {
                size = Long.parseLong(entryMatcher.group(3));
            } catch (NumberFormatException overflow) {
                return Optional.empty();
            }
            entries.add(
                    new Entry(
                            entryMatcher.group(1),
                            entryMatcher.group(2).toLowerCase(Locale.ROOT),
                            size));
        }
        if (entries.isEmpty()) {
            return Optional.empty();
        }
        Set<String> listed = new HashSet<>();
        for (Entry entry : entries) {
            if (!isPlainMarkdownName(entry.name()) || !listed.add(entry.name())) {
                return Optional.empty();
            }
        }

        Set<String> present = new HashSet<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(realDir)) {
            for (Path child : stream) {
                String name = child.getFileName().toString();
                if (MANIFEST_NAME.equals(name)) {
                    continue;
                }
                if (Files.isSymbolicLink(child) || !Files.isRegularFile(child)) {
                    return Optional.empty();
                }
                if (!isPlainMarkdownName(name) || !listed.contains(name)) {
                    return Optional.empty();
                }
                present.add(name);
            }
        }
        if (!present.equals(listed)) {
            return Optional.empty();
        }

        List<Entry> sorted = new ArrayList<>(entries);
        sorted.sort((a, b) -> a.name().compareTo(b.name()));
        List<String> names = new ArrayList<>();
        List<String> bodies = new ArrayList<>();
        long totalBytes = 0L;
        for (Entry entry : sorted) {
            Path file = realDir.resolve(entry.name());
            if (Files.isSymbolicLink(file) || !file.toRealPath().getParent().equals(realDir)) {
                return Optional.empty();
            }
            long size = Files.size(file);
            if (size != entry.size()
                    || size > MAX_SINGLE_FILE_BYTES
                    || totalBytes + size > MAX_TOTAL_BYTES) {
                return Optional.empty();
            }
            byte[] bytes = Files.readAllBytes(file);
            if (bytes.length != entry.size() || !sha256Hex(bytes).equals(entry.sha256())) {
                return Optional.empty();
            }
            String body = decodeUtf8Strict(bytes);
            if (body == null) {
                return Optional.empty();
            }
            totalBytes += bytes.length;
            names.add(entry.name());
            bodies.add(body);
        }
        return Optional.of(new ExternalLoad(numberDocs(names, bodies), version));
    }

    // ------------------------------------------------------------------
    // Helpers.
    // ------------------------------------------------------------------

    private static List<KnowledgeDoc> numberDocs(List<String> names, List<String> bodies) {
        List<KnowledgeDoc> docs = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            String body = bodies.get(i);
            docs.add(new KnowledgeDoc(i + 1, name, extractTitle(body, name), body));
        }
        return List.copyOf(docs);
    }

    static String extractTitle(String body, String fileName) {
        String content = body == null ? "" : body;
        if (content.startsWith("\uFEFF")) {
            content = content.substring(1);
        }
        String firstNonBlank = null;
        for (String line : content.split("\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("#")) {
                String heading = trimmed.replaceFirst("^#+\\s*", "").trim();
                if (!heading.isEmpty()) {
                    return truncate(heading, 120);
                }
            }
            if (firstNonBlank == null && !trimmed.isEmpty()) {
                firstNonBlank = trimmed;
            }
        }
        if (firstNonBlank != null) {
            return truncate(firstNonBlank, 120);
        }
        String stem = fileName;
        if (stem.toLowerCase(Locale.ROOT).endsWith(".md")) {
            stem = stem.substring(0, stem.length() - 3);
        }
        return stem;
    }

    private static String truncate(String value, int maxChars) {
        if (value.length() <= maxChars) {
            return value;
        }
        int end = maxChars;
        if (Character.isHighSurrogate(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(0, end);
    }

    private static boolean isPlainMarkdownName(String name) {
        if (name == null
                || name.isEmpty()
                || name.contains("/")
                || name.contains("\\")
                || name.contains("..")
                || !name.toLowerCase(Locale.ROOT).endsWith(".md")) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isISOControl(c)) {
                return false;
            }
        }
        return true;
    }

    private static String decodeUtf8Strict(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException invalid) {
            return null;
        }
    }

    private static byte[] readLimited(InputStream stream, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        while (total <= maxBytes) {
            int read = stream.read(buffer, 0, Math.min(buffer.length, maxBytes + 1 - total));
            if (read < 0) {
                break;
            }
            out.write(buffer, 0, read);
            total += read;
        }
        return out.toByteArray();
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
