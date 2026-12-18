package dev.fugu.rpg.tab;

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
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Per-player TAB preferences owned by FuguRpg: lifetime XP visibility, AFK visibility, and the one
 * representative Jobs job.
 *
 * <p>Reads happen from the TAB provider, so after {@link #load()} every getter is memory only.
 * The map is a volatile immutable snapshot: a write builds a new map and swaps it, exactly like
 * {@link JobsTabCache}. A reader that races with an update sees either the complete old snapshot or
 * the complete new one, never a half-applied map. An old {@link PlayerPreferences} record stays
 * immutable and safe to use.
 *
 * <p>{@link #save()} writes a temporary file and moves it into place to avoid a half-written file.
 * While the store is corrupt, {@code save()} refuses to write at all, so a shutdown save cannot
 * overwrite the broken file with an empty (all-public) one; an explicit change repairs the store
 * and re-enables saving.
 *
 * <p>When the file is structurally broken, every player falls back to the non-public side. A
 * broken store must never make private values public.
 */
public final class TabRpgPreferences {
    private static final String ROOT = "players";
    /** YAML null tokens as written inline ({@code null} / {@code ~}), never part of a longer word. */
    private static final Pattern NULL_TOKEN =
            Pattern.compile("(?i)(?<![A-Za-z0-9_])(?:null|~)(?![A-Za-z0-9_])");
    /** A colon directly followed (after optional spaces/tabs) by {@code ,} or {@code }}: empty flow value. */
    private static final Pattern FLOW_EMPTY_VALUE = Pattern.compile(":(?=\\s*[,}])");

    /** One player's preferences. Missing keys mean public, and an empty job means "first job". */
    public record PlayerPreferences(
            boolean lifetimeXpPublic, boolean afkPublic, String representativeJob) {
        public PlayerPreferences {
            representativeJob = representativeJob == null ? "" : representativeJob.trim();
        }

        public static final PlayerPreferences DEFAULT =
                new PlayerPreferences(true, true, "");

        public PlayerPreferences withLifetimeXpPublic(boolean visible) {
            return new PlayerPreferences(visible, afkPublic, representativeJob);
        }

        public PlayerPreferences withAfkPublic(boolean visible) {
            return new PlayerPreferences(lifetimeXpPublic, visible, representativeJob);
        }

        public PlayerPreferences withRepresentativeJob(String jobName) {
            return new PlayerPreferences(lifetimeXpPublic, afkPublic, jobName);
        }
    }

    /**
     * One immutable store snapshot. Swapping this single reference makes the map and the corrupt
     * flag change together, so a concurrent reader cannot observe "new map + old corrupt state".
     */
    private record State(Map<UUID, PlayerPreferences> prefs, boolean corrupt) {
        private State {
            prefs = Map.copyOf(prefs);
        }
    }

    private final Path file;
    private final Logger logger;
    private volatile State state = new State(Map.of(), false);
    // Only touched by the synchronized load/save entry points: warns once per corrupt episode.
    private boolean corruptSaveWarned;

    public TabRpgPreferences(Path file, Logger logger) {
        this.file = Objects.requireNonNull(file, "file");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    public synchronized void load() {
        corruptSaveWarned = false;
        if (!Files.isRegularFile(file)) {
            state = new State(Map.of(), false);
            return;
        }
        // SnakeYAML drops null-valued keys entirely (the "players" root, a player entry, and
        // leaves such as "lifetime-xp:"), so the section checks below would mistake those
        // present-null shapes for missing (public-default) values. Scan the raw text first
        // and fail closed (corrupt, which also makes save() preserve the file) on them and
        // on a duplicate root. An empty/comment-only file and "players: {}" have no such
        // shape and stay legitimate empty stores.
        String text;
        try {
            text = Files.readString(file);
        } catch (IOException | RuntimeException ex) {
            state = new State(Map.of(), true);
            logger.log(Level.WARNING, "tab-rpg.yml unreadable; TAB privacy falls back to hidden", ex);
            return;
        }
        if (hasDamagedShape(text)) {
            state = new State(Map.of(), true);
            logger.warning(
                    "tab-rpg.yml has a null or duplicate 'players' shape;"
                            + " TAB privacy falls back to hidden");
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file.toFile());
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            state = new State(Map.of(), true);
            logger.log(Level.WARNING, "tab-rpg.yml unreadable; TAB privacy falls back to hidden", ex);
            return;
        }
        Map<UUID, PlayerPreferences> next = new HashMap<>();
        boolean nextCorrupt = false;
        ConfigurationSection players = yaml.getConfigurationSection(ROOT);
        if (players == null) {
            if (!yaml.getKeys(false).isEmpty()) {
                nextCorrupt = true;
                logger.warning("tab-rpg.yml has no players section; TAB privacy falls back to hidden");
            }
            state = new State(Map.of(), nextCorrupt);
            return;
        }
        for (String key : players.getKeys(false)) {
            UUID id;
            try {
                id = UUID.fromString(key);
            } catch (IllegalArgumentException ex) {
                nextCorrupt = true;
                logger.warning("tab-rpg.yml has a non-UUID player key; TAB privacy falls back to hidden");
                continue;
            }
            ConfigurationSection section = players.getConfigurationSection(key);
            if (section == null) {
                nextCorrupt = true;
                continue;
            }
            next.put(
                    id,
                    new PlayerPreferences(
                            readPublic(section, "lifetime-xp"),
                            readPublic(section, "afk"),
                            section.getString("representative-job", "")));
        }
        // One swap after the whole file is parsed: readers never observe a partially loaded map.
        state = new State(next, nextCorrupt);
    }

    /** One meaningful (non-blank, non-comment) line inside the {@code players:} block. */
    private record BlockLine(int indent, String valueAfterColon) {}

    /**
     * Raw-text scan for the shapes SnakeYAML silently drops on load. Damaged shapes: a
     * duplicate top-level {@code players} key; a present-null root (an inline null token
     * {@code players: null} / {@code players: ~} with space- or tab-separated comments, or a
     * block {@code players:} / {@code players: # comment} with no entries under it); any
     * block line whose value is empty with no deeper-indented child following it (a null
     * player entry or a null leaf such as {@code lifetime-xp:}); an inline null token inside
     * the block ({@code <uuid>: null}, {@code afk: ~}, {@code {uuid: null}}); and an empty
     * flow value ({@code {uuid:}} / {@code {lifetime-xp:}}). A block form with complete
     * entries, flow values with complete entries, {@code players: {}}, and a file with no
     * {@code players} key at all (empty or comment-only) are not damaged here; a non-map
     * scalar root is left to the YAML section check in {@link #load()}. A leading BOM,
     * quoted keys, and document markers are not mistaken for content.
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
            // No root at all: an empty/comment-only file is a legitimate empty store;
            // the YAML checks in load() decide the rest.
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
                // Inline null values and empty flow values ("{uuid: null}", "{uuid:}",
                // "{lifetime-xp:}") are dropped by SnakeYAML exactly like a valueless
                // line, so they must fail closed here instead of publishing that player.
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

    /** Public is the default; an unknown token is hidden so a typo cannot leak a value. */
    private static boolean readPublic(ConfigurationSection section, String key) {
        String raw = section.getString(key);
        if (raw == null) {
            return true;
        }
        return "public".equalsIgnoreCase(raw.trim());
    }

    public boolean corrupt() {
        return state.corrupt();
    }

    public PlayerPreferences effective(UUID playerId) {
        // One volatile read: map and corrupt flag are one immutable snapshot.
        State snapshot = state;
        if (snapshot.corrupt()) {
            return new PlayerPreferences(false, false, "");
        }
        PlayerPreferences found = playerId == null ? null : snapshot.prefs().get(playerId);
        return found == null ? PlayerPreferences.DEFAULT : found;
    }

    public boolean lifetimeXpPublic(UUID playerId) {
        return effective(playerId).lifetimeXpPublic();
    }

    public boolean afkPublic(UUID playerId) {
        return effective(playerId).afkPublic();
    }

    /** Empty means "no explicit choice"; the first joined job is used for display. */
    public String representativeJob(UUID playerId) {
        return effective(playerId).representativeJob();
    }

    public synchronized void setLifetimeXpPublic(UUID playerId, boolean visible) {
        update(playerId, effective(playerId).withLifetimeXpPublic(visible));
    }

    public synchronized void setAfkPublic(UUID playerId, boolean visible) {
        update(playerId, effective(playerId).withAfkPublic(visible));
    }

    public synchronized void setRepresentativeJob(UUID playerId, String jobName) {
        update(playerId, effective(playerId).withRepresentativeJob(jobName));
    }

    public synchronized void clearRepresentativeJob(UUID playerId) {
        update(playerId, effective(playerId).withRepresentativeJob(""));
    }

    private void update(UUID playerId, PlayerPreferences next) {
        if (playerId == null) {
            return;
        }
        State current = state;
        Map<UUID, PlayerPreferences> copy = new HashMap<>(current.prefs());
        if (next.equals(PlayerPreferences.DEFAULT)) {
            copy.remove(playerId);
        } else {
            copy.put(playerId, next);
        }
        // Swap a complete immutable snapshot. A reader racing with this sees old or new, never
        // partial, and a successful explicit change also repairs the corrupt flag in one step.
        state = new State(copy, false);
        corruptSaveWarned = false;
        save();
    }

    public synchronized void save() {
        if (state.corrupt()) {
            // Never overwrite a broken file with the (empty, all-public) fallback snapshot: the
            // next load would then read it as valid and publish everyone's values. Preserve the
            // broken file so fail-closed keeps holding until an explicit change repairs it.
            if (!corruptSaveWarned) {
                corruptSaveWarned = true;
                logger.warning(
                        "tab-rpg.yml is corrupt; skipping save so the broken file is preserved"
                                + " (TAB privacy stays hidden until an explicit change repairs it)");
            }
            return;
        }
        Map<UUID, PlayerPreferences> snapshot = state.prefs();
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, PlayerPreferences> entry : snapshot.entrySet()) {
            String base = ROOT + "." + entry.getKey();
            PlayerPreferences value = entry.getValue();
            yaml.set(base + ".lifetime-xp", value.lifetimeXpPublic() ? "public" : "hidden");
            yaml.set(base + ".afk", value.afkPublic() ? "public" : "hidden");
            if (!value.representativeJob().isEmpty()) {
                yaml.set(base + ".representative-job", value.representativeJob());
            }
        }
        Path parent = file.getParent();
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            yaml.save(temp.toFile());
            try {
                Files.move(
                        temp,
                        file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.WARNING, "tab-rpg.yml save failed", ex);
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // best effort
            }
        }
    }

    /** Test/diagnostics hook. */
    public int size() {
        return state.prefs().size();
    }
}
