package dev.fugu.companion.client.emoji;

import dev.fugu.companion.client.emoji.DiscordEmojiCatalog.Catalog;
import dev.fugu.companion.client.emoji.DiscordEmojiCatalog.Entry;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;

/** Client state for synced Discord server emojis, preferences, recents, and shortcode input helpers. */
public final class DiscordEmojiClientState {
    public static final int MAX_RECENT = 18;

    private static final DiscordEmojiClientState INSTANCE = new DiscordEmojiClientState();

    public record ShortcodeSpan(int colonIndex, int endIndex, String query) {}

    public record InsertResult(String text, int cursorPos) {}

    private Catalog catalog = Catalog.EMPTY;
    private boolean userAnimated = true;
    private final List<String> recentIds = new ArrayList<>();
    private Path file;
    private boolean loaded;

    public DiscordEmojiClientState() {}

    public static DiscordEmojiClientState get() {
        return INSTANCE;
    }

    public synchronized void ensureLoaded(Path gameDir) {
        if (loaded || gameDir == null) {
            return;
        }
        Path target = gameDir.resolve("config").resolve("fugu-companion").resolve("emoji.properties");
        loadFromFile(target);
    }

    public synchronized void loadFromFile(Path propertiesFile) {
        this.file = propertiesFile;
        this.loaded = true;
        if (propertiesFile == null) {
            return;
        }
        try {
            Path parent = propertiesFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            if (!Files.isRegularFile(propertiesFile)) {
                writeFile();
                return;
            }
            Properties p = new Properties();
            try (Reader reader = Files.newBufferedReader(propertiesFile, StandardCharsets.UTF_8)) {
                p.load(reader);
            }
            userAnimated = parseBoolean(p.getProperty("emojiAnimated"), true);
            recentIds.clear();
            String rawRecent = p.getProperty("recentIds", "");
            if (rawRecent != null && !rawRecent.isBlank()) {
                for (String token : rawRecent.split(",")) {
                    String id = token.trim();
                    if (DiscordEmojiCatalog.isValidId(id) && !recentIds.contains(id)) {
                        recentIds.add(id);
                        if (recentIds.size() >= MAX_RECENT) {
                            break;
                        }
                    }
                }
            }
        } catch (IOException ignored) {
            // Keep safe defaults on corrupt/unreadable config
        }
    }

    public synchronized void onCatalog(Catalog next) {
        this.catalog = next == null ? Catalog.EMPTY : next;
    }

    public synchronized Catalog catalog() {
        return catalog;
    }

    public synchronized void reset() {
        this.catalog = Catalog.EMPTY;
    }

    public synchronized boolean userAnimated() {
        return userAnimated;
    }

    public synchronized boolean isAnimatedEffective() {
        return catalog.animatedEnabled() && userAnimated;
    }

    public synchronized void setUserAnimated(boolean value) {
        if (this.userAnimated != value) {
            this.userAnimated = value;
            save();
        }
    }

    public synchronized boolean toggleUserAnimated() {
        this.userAnimated = !this.userAnimated;
        save();
        return this.userAnimated;
    }

    public synchronized void recordRecent(String emojiId) {
        if (!DiscordEmojiCatalog.isValidId(emojiId)) {
            return;
        }
        recentIds.remove(emojiId);
        recentIds.add(0, emojiId);
        while (recentIds.size() > MAX_RECENT) {
            recentIds.remove(recentIds.size() - 1);
        }
        save();
    }

    public synchronized List<String> recentIds() {
        return List.copyOf(recentIds);
    }

    public synchronized List<Entry> recentEntries() {
        if (recentIds.isEmpty() || catalog.emojis().isEmpty()) {
            return List.of();
        }
        List<Entry> out = new ArrayList<>(recentIds.size());
        for (String id : recentIds) {
            Optional<Entry> found = catalog.byId(id);
            if (found.isPresent() && found.get().usable()) {
                out.add(found.get());
            }
        }
        return List.copyOf(out);
    }

    public synchronized List<Entry> searchUsable(String query, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        List<Entry> usable = catalog.usableEmojis();
        if (usable.isEmpty()) {
            return List.of();
        }
        String trimmed = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            return usable.size() <= limit ? usable : usable.subList(0, limit);
        }
        List<Entry> prefix = new ArrayList<>();
        List<Entry> contains = new ArrayList<>();
        for (Entry e : usable) {
            String aliasLower = e.alias().toLowerCase(Locale.ROOT);
            String nameLower = e.name().toLowerCase(Locale.ROOT);
            if (aliasLower.startsWith(trimmed) || nameLower.startsWith(trimmed)) {
                prefix.add(e);
            } else if (aliasLower.contains(trimmed) || nameLower.contains(trimmed)) {
                contains.add(e);
            }
        }
        List<Entry> out = new ArrayList<>(Math.min(limit, prefix.size() + contains.size()));
        for (Entry e : prefix) {
            if (out.size() >= limit) {
                return List.copyOf(out);
            }
            out.add(e);
        }
        for (Entry e : contains) {
            if (out.size() >= limit) {
                return List.copyOf(out);
            }
            out.add(e);
        }
        return List.copyOf(out);
    }

    /**
     * Extracts the active {@code :partial} query immediately before {@code cursorPos}, or {@code
     * null} if the cursor is not in an emoji shortcode (rejecting {@code 12:30} and URLs).
     */
    public static String extractShortcodeQuery(String input, int cursorPos) {
        ShortcodeSpan span = findShortcodeSpan(input, cursorPos);
        return span == null ? null : span.query();
    }

    public static ShortcodeSpan findShortcodeSpan(String input, int cursorPos) {
        if (input == null || input.isEmpty()) {
            return null;
        }
        int end = Math.max(0, Math.min(cursorPos, input.length()));
        if (end == 0) {
            return null;
        }
        int idx = end - 1;
        while (idx >= 0) {
            char c = input.charAt(idx);
            if (c == ':') {
                break;
            }
            if (!isShortcodeBodyChar(c)) {
                return null;
            }
            idx--;
        }
        if (idx < 0 || input.charAt(idx) != ':') {
            return null;
        }
        // Reject digits/letters/underscore/< directly before ':' (e.g. 12:30, http:, foo:bar)
        if (idx > 0 && isBlockedBeforeColon(input.charAt(idx - 1))) {
            return null;
        }
        // Reject if the whitespace-delimited token containing ':' is an http(s):// URL
        int tokenStart = idx;
        while (tokenStart > 0 && !Character.isWhitespace(input.charAt(tokenStart - 1))) {
            tokenStart--;
        }
        String tokenLower = input.substring(tokenStart, end).toLowerCase(Locale.ROOT);
        if (tokenLower.startsWith("http://") || tokenLower.startsWith("https://")) {
            return null;
        }
        String query = input.substring(idx + 1, end);
        return new ShortcodeSpan(idx, end, query);
    }

    public static InsertResult insertShortcode(String input, int cursorPos, String alias) {
        String safeInput = input == null ? "" : input;
        int pos = Math.max(0, Math.min(cursorPos, safeInput.length()));
        if (!DiscordEmojiCatalog.isValidName(alias)) {
            return new InsertResult(safeInput, pos);
        }
        String inserted = ":" + alias + ": ";
        ShortcodeSpan span = findShortcodeSpan(safeInput, pos);
        if (span != null) {
            String next =
                    safeInput.substring(0, span.colonIndex())
                            + inserted
                            + safeInput.substring(span.endIndex());
            return new InsertResult(next, span.colonIndex() + inserted.length());
        }
        String next = safeInput.substring(0, pos) + inserted + safeInput.substring(pos);
        return new InsertResult(next, pos + inserted.length());
    }

    private static boolean isShortcodeBodyChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
    }

    private static boolean isBlockedBeforeColon(char c) {
        return isShortcodeBodyChar(c) || c == '<';
    }

    private void save() {
        if (file == null) {
            return;
        }
        try {
            writeFile();
        } catch (IOException ignored) {
            // Non-fatal persistence failure
        }
    }

    private void writeFile() throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        StringBuilder body = new StringBuilder();
        body.append("emojiAnimated=").append(userAnimated).append('\n');
        body.append("recentIds=").append(String.join(",", recentIds)).append('\n');
        Path tmp = parent == null ? Path.of(file.getFileName() + ".tmp") : parent.resolve(file.getFileName() + ".tmp");
        Files.writeString(tmp, body.toString(), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static boolean parseBoolean(String raw, boolean fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(trimmed)) {
            return true;
        }
        if ("false".equals(trimmed)) {
            return false;
        }
        return fallback;
    }
}
