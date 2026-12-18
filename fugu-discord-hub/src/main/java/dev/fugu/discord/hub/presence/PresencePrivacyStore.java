package dev.fugu.discord.hub.presence;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Per-player "publish my Discord presence" switch. Default is public.
 *
 * <p>Only opted-out players are stored, so a missing file means everyone is public. A damaged file
 * is treated as "everyone opted out" (fail-closed) and refuses writes until an operator fixes it,
 * because a partial rewrite would silently publish players whose entries were lost.
 *
 * <p>The store never copies this state into Core coordinate settings and never keeps a Discord id.
 * A write either replaces the file atomically or leaves both the file and the in-memory state
 * unchanged; a failed save is reported to the caller instead of pretending it succeeded.
 */
public final class PresencePrivacyStore {
    public enum Visibility {
        PUBLIC,
        HIDDEN
    }

    private static final String ROOT = "presence";
    /** YAML null tokens as written inline ({@code null} / {@code ~}), never part of a longer word. */
    private static final Pattern NULL_TOKEN =
            Pattern.compile("(?i)(?<![A-Za-z0-9_])(?:null|~)(?![A-Za-z0-9_])");
    /** A colon directly followed (after optional spaces/tabs) by {@code ,} or {@code }}: empty flow value. */
    private static final Pattern FLOW_EMPTY_VALUE = Pattern.compile(":(?=\\s*[,}])");
    private static final int FORMAT_VERSION = 1;

    private final Path file;
    private final Logger logger;
    // Immutable snapshot swapped in one atomic reference assignment on every successful write,
    // so concurrent readers see either the old or the new state, never a cleared intermediate.
    private volatile Map<UUID, Boolean> hidden = Map.of();
    private volatile boolean corrupt;

    public PresencePrivacyStore(Path file, Logger logger) {
        this.file = Objects.requireNonNull(file, "file").toAbsolutePath();
        this.logger = Objects.requireNonNull(logger, "logger");
        load();
    }

    /** A null target or a damaged store is never published. */
    public Visibility visibility(UUID playerId) {
        if (playerId == null || corrupt) {
            return Visibility.HIDDEN;
        }
        Map<UUID, Boolean> snapshot = hidden;
        return snapshot.containsKey(playerId) ? Visibility.HIDDEN : Visibility.PUBLIC;
    }

    public boolean isPublic(UUID playerId) {
        return visibility(playerId) == Visibility.PUBLIC;
    }

    public boolean isCorrupt() {
        return corrupt;
    }

    public int hiddenCount() {
        return hidden.size();
    }

    /**
     * Persists one player's choice.
     *
     * @return false when the store is damaged or the file could not be replaced. In that case the
     *     previous state is kept, so callers must not report success.
     */
    public synchronized boolean setPublic(UUID playerId, boolean publicPresence) {
        Objects.requireNonNull(playerId, "playerId");
        if (corrupt) {
            logger.warning("presence-privacy store is damaged; refusing to change visibility");
            return false;
        }
        boolean currentlyPublic = !hidden.containsKey(playerId);
        if (currentlyPublic == publicPresence) {
            return true;
        }
        Map<UUID, Boolean> next = new HashMap<>(hidden);
        if (publicPresence) {
            next.remove(playerId);
        } else {
            next.put(playerId, Boolean.TRUE);
        }
        if (!write(next)) {
            return false;
        }
        hidden = Map.copyOf(next);
        return true;
    }

    Path file() {
        return file;
    }

    private void load() {
        if (!Files.isRegularFile(file)) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            // SnakeYAML drops null-valued keys entirely (the "presence" root and a player
            // entry such as "presence.<uuid>: null"), so yaml.get(ROOT) below would mistake
            // those present-null shapes for a missing (public-default) store. Scan the raw
            // text first and fail closed on them and on a duplicate root. An
            // empty/comment-only file and "presence: {}" have no such shape and stay
            // legitimate (public-default) stores.
            String text = Files.readString(file);
            if (hasDamagedShape(text)) {
                corrupt = true;
                logger.warning(
                        "presence-privacy.yml has a null or duplicate 'presence' shape; "
                                + "Discord presence stays hidden for everyone");
                return;
            }
            yaml.loadFromString(text);
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            corrupt = true;
            logger.log(
                    Level.WARNING,
                    "presence-privacy.yml is unreadable; Discord presence stays hidden for everyone",
                    ex);
            return;
        }
        Object root = yaml.get(ROOT);
        if (root == null) {
            return;
        }
        if (!(root instanceof org.bukkit.configuration.ConfigurationSection section)) {
            corrupt = true;
            logger.warning(
                    "presence-privacy.yml has a non-map 'presence' root; "
                            + "Discord presence stays hidden for everyone");
            return;
        }
        Map<UUID, Boolean> loaded = new HashMap<>();
        for (String key : section.getKeys(false)) {
            UUID playerId;
            try {
                playerId = UUID.fromString(key);
            } catch (IllegalArgumentException ex) {
                // A non-UUID key means the file was not written by this store (or was edited
                // badly): treat the whole file as damaged instead of silently dropping the
                // entry and publishing whoever it belonged to on the next rewrite.
                corrupt = true;
                logger.warning(
                        "presence-privacy.yml has a non-UUID key; "
                                + "Discord presence stays hidden for everyone");
                hidden = Map.of();
                return;
            }
            String raw = section.getString(key, "hidden");
            if ("public".equalsIgnoreCase(raw)) {
                continue;
            }
            // Anything that is not an explicit "public" stays hidden (fail-closed).
            loaded.put(playerId, Boolean.TRUE);
        }
        hidden = Map.copyOf(loaded);
    }

    /** One meaningful (non-blank, non-comment) line inside the {@code presence:} block. */
    private record BlockLine(int indent, String valueAfterColon) {}

    /**
     * Raw-text scan for the shapes SnakeYAML silently drops on load. Damaged shapes: a
     * duplicate top-level {@code presence} key; a present-null root (an inline null token
     * {@code presence: null} / {@code presence: ~} with space- or tab-separated comments, or
     * a block {@code presence:} / {@code presence: # comment} with no entries under it); any
     * block line whose value is empty with no deeper-indented child following it (a null
     * player entry); an inline null token inside the block ({@code <uuid>: null},
     * {@code {uuid: ~}}); and an empty flow value ({@code {uuid:}}). A block form with
     * complete entries, flow values with complete entries, {@code presence: {}}, and a file
     * with no {@code presence} key at all (empty, comment-only, or version-only) are not
     * damaged here; a non-map scalar root is left to the YAML check in {@code load()}. A
     * leading BOM, quoted keys, and document markers are not mistaken for content.
     */
    private static boolean hasDamagedShape(String text) {
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        String[] lines = text.split("\\R", -1);
        int rootIndex = -1;
        String rootInline = null;
        int rootCount = 0;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String stripped = line.strip();
            if (stripped.isEmpty() || stripped.startsWith("#")) {
                continue;
            }
            if (stripped.equals("---") || stripped.equals("...")) {
                continue;
            }
            boolean topLevel = !line.isEmpty() && !Character.isWhitespace(line.charAt(0));
            if (stripped.length() > 3
                    && (stripped.startsWith("---") || stripped.startsWith("..."))
                    && Character.isWhitespace(stripped.charAt(3))) {
                if (stripped.startsWith("...")) {
                    continue;
                }
                stripped = stripped.substring(3).stripLeading();
                if (stripped.isEmpty() || stripped.startsWith("#")) {
                    continue;
                }
                topLevel = true;
            }
            if (!topLevel) {
                continue;
            }
            String keyName;
            String inline;
            if (stripped.startsWith("\"") || stripped.startsWith("'")) {
                char quote = stripped.charAt(0);
                int close = stripped.indexOf(quote, 1);
                if (close < 0) {
                    continue;
                }
                String rest = stripped.substring(close + 1).stripLeading();
                if (!rest.startsWith(":")) {
                    continue;
                }
                keyName = stripped.substring(1, close);
                inline = rest.substring(1);
            } else {
                int colon = stripped.indexOf(':');
                if (colon < 0) {
                    continue;
                }
                keyName = stripped.substring(0, colon).strip();
                inline = stripped.substring(colon + 1);
            }
            if (!ROOT.equals(keyName)) {
                continue;
            }
            rootCount++;
            if (rootCount > 1) {
                // A repeated root makes SnakeYAML drop/override earlier content; never
                // trust which block survived.
                return true;
            }
            String normalized = stripTrailingComment(inline.strip());
            if (!normalized.isEmpty() && NULL_TOKEN.matcher(normalized).find()) {
                return true;
            }
            if (normalized.contains("{") && FLOW_EMPTY_VALUE.matcher(normalized).find()) {
                return true;
            }
            if (rootIndex < 0) {
                rootIndex = i;
                rootInline = normalized;
            }
        }
        if (rootIndex < 0) {
            // No root at all: an empty/comment-only file and a version-only file are
            // legitimate empty stores; the YAML checks in load() decide the rest.
            return false;
        }
        if (rootInline != null && !rootInline.isEmpty()) {
            // Flow/scalar root: inline nulls and empty flow values were rejected above;
            // the YAML section check in load() handles a non-map scalar.
            return false;
        }
        // Block form: collect the meaningful indented lines under the root.
        List<BlockLine> block = new ArrayList<>();
        for (int j = rootIndex + 1; j < lines.length; j++) {
            String line = lines[j];
            String stripped = line.strip();
            if (stripped.isEmpty() || stripped.startsWith("#")) {
                continue;
            }
            if (stripped.equals("---") || stripped.equals("...")) {
                break;
            }
            if (!line.isEmpty() && !Character.isWhitespace(line.charAt(0))) {
                break;
            }
            int indent = 0;
            while (indent < line.length() && line.charAt(indent) == ' ') {
                indent++;
            }
            int colon = stripped.indexOf(':');
            String after = colon >= 0 ? stripped.substring(colon + 1).strip() : "";
            block.add(new BlockLine(indent, stripTrailingComment(after)));
        }
        if (block.isEmpty()) {
            return true;
        }
        for (int i = 0; i < block.size(); i++) {
            BlockLine current = block.get(i);
            if (!current.valueAfterColon().isEmpty()) {
                // Inline null values and empty flow values ("{uuid: null}", "{uuid:}")
                // are dropped by SnakeYAML exactly like a valueless line, so they must
                // fail closed here instead of publishing that player.
                if (NULL_TOKEN.matcher(current.valueAfterColon()).find()) {
                    return true;
                }
                if (current.valueAfterColon().contains("{")
                        && FLOW_EMPTY_VALUE.matcher(current.valueAfterColon()).find()) {
                    return true;
                }
                continue;
            }
            boolean hasChild =
                    i + 1 < block.size() && block.get(i + 1).indent() > current.indent();
            if (!hasChild) {
                return true;
            }
        }
        return false;
    }

    private static String stripTrailingComment(String value) {
        // A comment may follow a space or a tab ("null # c" / "null\t# c"); cut at the
        // earliest of the two so a tab-separated comment cannot smuggle a null past.
        int comment = value.indexOf(" #");
        int tabComment = value.indexOf("\t#");
        if (tabComment >= 0 && (comment < 0 || tabComment < comment)) {
            comment = tabComment;
        }
        String trimmed = comment >= 0 ? value.substring(0, comment).strip() : value.strip();
        return trimmed.startsWith("#") ? "" : trimmed;
    }

    private boolean write(Map<UUID, Boolean> next) {
        try {
            Path dir = file.getParent();
            if (dir == null) {
                throw new IOException("presence-privacy.yml has no parent directory");
            }
            Files.createDirectories(dir);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.options().setHeader(
                    java.util.List.of(
                            "Per-player Discord presence publication.",
                            "Only opted-out players are listed. Missing entry = public.",
                            "Default is public. Written by /discordstatus toggle."));
            yaml.set("version", FORMAT_VERSION);
            for (UUID playerId : next.keySet()) {
                yaml.set(ROOT + "." + playerId, "hidden");
            }
            Path tmp = Files.createTempFile(dir, "presence-privacy.yml.", ".tmp");
            try {
                yaml.save(tmp.toFile());
                try {
                    Files.move(
                            tmp,
                            file,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
            return true;
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.WARNING, "Failed to save presence-privacy.yml; state unchanged", ex);
            return false;
        }
    }
}
