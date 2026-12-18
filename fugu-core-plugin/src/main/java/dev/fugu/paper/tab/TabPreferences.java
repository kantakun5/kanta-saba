package dev.fugu.paper.tab;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.regex.Pattern;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Core-owned TAB privacy store (B-134 L-2 / §7.2). Cash is public by default and only an explicit
 * opt-out hides it, on the server side.
 *
 * <p>Safety rules:
 *
 * <ul>
 *   <li>A missing file is the public default; an unreadable or corrupt file makes every value
 *       HIDDEN until an admin repairs it. A broken store never publishes more.
 *   <li>A stored value that is not a boolean is treated as an opt-out for that player.
 *   <li>Saving is tmp + atomic move, so a crash cannot leave a half-written privacy file.
 * </ul>
 *
 * <p>This class holds no tab values, only the visibility flags. It is safe to read from an async
 * placeholder thread.
 */
public final class TabPreferences {
    public static final String FILE_NAME = "tab-preferences.yml";
    private static final String CASH_KEY = "cash-visible";
    /** YAML null tokens as written inline ({@code players: null}, {@code players: ~}, …). */
    private static final Pattern NULL_TOKEN =
            Pattern.compile("(?i)(?<![A-Za-z0-9_])(?:null|~)(?![A-Za-z0-9_])");
    /** A colon directly followed (after optional spaces) by {@code ,} or {@code }}: an empty flow value. */
    private static final Pattern FLOW_EMPTY_VALUE = Pattern.compile(":(?=\\s*[,}])");

    /** Immutable (map, degraded) pair swapped in one volatile write, so readers never see a torn state. */
    private record State(Map<UUID, Boolean> cashVisible, boolean degraded) {}

    private final Path file;
    private final Logger logger;
    private volatile State state = new State(Map.of(), false);

    public TabPreferences(Path dataFolder, Logger logger) {
        this.file = Objects.requireNonNull(dataFolder, "dataFolder").resolve(FILE_NAME);
        this.logger = Objects.requireNonNull(logger, "logger");
        reload();
    }

    /**
     * Re-reads the file. A corrupt file degrades to "everything hidden". The new state is built in
     * a local map and swapped in atomically; a failed parse keeps the previous opt-outs and only
     * flips {@code degraded}, so there is no empty-map window and no fail-open.
     */
    public synchronized void reload() {
        if (!Files.exists(file)) {
            state = new State(Map.of(), false);
            return;
        }
        Map<UUID, Boolean> parsed = new HashMap<>();
        boolean parsedDegraded = false;
        try {
            // SnakeYAML drops null-valued keys entirely ("players:", "players: null", and
            // "players.<uuid>:" all vanish on load), so isSet/section checks alone would swap
            // in an empty public map. Scan the raw text first and fail closed (previous opt-outs
            // preserved, degraded) on those shapes. Blank/comment-only files and "players: {}"
            // are legitimate empty stores and pass through untouched.
            String damage = damagedPlayersShape(Files.readString(file, StandardCharsets.UTF_8));
            if (damage != null) {
                state = new State(state.cashVisible(), true);
                logger.warning(
                        "TAB privacy store damaged (" + damage + "); cash is HIDDEN for"
                                + " everyone until it is fixed");
                return;
            }
            // loadConfiguration(File) swallows parse errors and returns an empty config, which
            // would fail open (everyone public). load(File) throws instead, so breakage is visible.
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.load(file.toFile());
            ConfigurationSection players = yaml.getConfigurationSection("players");
            if (players == null && yaml.isSet("players")) {
                // "players: true" style corruption: the key exists but is not a section. Fail
                // closed like a parse error (degraded, everyone hidden) and keep the previous
                // opt-outs instead of swapping in an empty public map.
                state = new State(state.cashVisible(), true);
                logger.warning(
                        "TAB privacy store 'players' is not a section; cash is HIDDEN for"
                                + " everyone until it is fixed");
                return;
            }
            if (players != null) {
                for (String rawKey : players.getKeys(false)) {
                    UUID id;
                    try {
                        id = UUID.fromString(rawKey);
                    } catch (IllegalArgumentException ex) {
                        parsedDegraded = true;
                        logger.warning("TAB privacy store has a non-UUID key: " + rawKey);
                        continue;
                    }
                    ConfigurationSection entry = players.getConfigurationSection(rawKey);
                    if (entry == null) {
                        // "players.<uuid>: false" style corruption: hide rather than guess.
                        parsedDegraded = true;
                        parsed.put(id, Boolean.FALSE);
                        continue;
                    }
                    Object value = entry.get(CASH_KEY);
                    if (value == null) {
                        continue;
                    }
                    if (value instanceof Boolean visible) {
                        parsed.put(id, visible);
                    } else {
                        parsedDegraded = true;
                        parsed.put(id, Boolean.FALSE);
                    }
                }
            }
        } catch (IOException
                | InvalidConfigurationException
                | RuntimeException
                | LinkageError ex) {
            // Fail closed: hide everyone, but keep the previously loaded opt-outs untouched.
            state = new State(state.cashVisible(), true);
            logger.log(
                    Level.WARNING,
                    "TAB privacy store unreadable; cash is HIDDEN for everyone until it is fixed",
                    ex);
            return;
        }
        state = new State(Map.copyOf(parsed), parsedDegraded);
    }

    /** One meaningful (non-blank, non-comment) line inside the {@code players:} block. */
    private record BlockLine(int indent, String valueAfterColon) {}

    /**
     * Raw-text scan for the null shapes SnakeYAML silently drops on load. Returns a short reason
     * when the store is damaged in a way that must fail closed, or {@code null} when the text is
     * a legitimate store (including empty/comment-only files and {@code players: {}}).
     *
     * <p>Damaged shapes: meaningful content with no top-level {@code players:} key at all; a
     * duplicate top-level {@code players:} key; an inline null ({@code players: null} /
     * {@code players: ~} / a flow null token); a block-style {@code players:} (including
     * {@code players: # comment}) with no entries under it; any key inside the block whose line
     * has no value and no deeper-indented child following it (a null player entry, or a null
     * {@code cash-visible} leaf); any inline null token as a value inside the block (a player
     * entry or {@code cash-visible} leaf written as {@code <uuid>: null} /
     * {@code cash-visible: ~}); and an empty flow value ({@code {cash-visible:}} /
     * {@code {cash-visible: }}). Scalar values such as {@code players: true} are left to the
     * YAML section check in {@link #reload()}.
     *
     * <p>A leading BOM, quoted top-level keys ({@code "players":} / {@code 'players':}), and
     * document markers ({@code ---} / {@code ...}) on their own are not mistaken for content.
     */
    private static String damagedPlayersShape(String text) {
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        String[] lines = text.split("\\R", -1);
        boolean meaningful = false;
        int playersIndex = -1;
        String playersInline = null;
        int playersCount = 0;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String stripped = line.strip();
            if (stripped.isEmpty() || stripped.startsWith("#")) {
                continue;
            }
            if (stripped.equals("---") || stripped.equals("...")) {
                continue;
            }
            if (stripped.startsWith("--- ")) {
                stripped = stripped.substring(4).stripLeading();
                if (stripped.isEmpty() || stripped.startsWith("#")) {
                    continue;
                }
            } else if (stripped.startsWith("... ")) {
                continue;
            }
            meaningful = true;
            if (!line.isEmpty() && !Character.isWhitespace(line.charAt(0))) {
                String keyName = null;
                String inline = null;
                if (stripped.startsWith("\"") || stripped.startsWith("'")) {
                    char quote = stripped.charAt(0);
                    int close = stripped.indexOf(quote, 1);
                    if (close > 1) {
                        String rest = stripped.substring(close + 1).stripLeading();
                        if (rest.startsWith(":")) {
                            keyName = stripped.substring(1, close);
                            inline = rest.substring(1).strip();
                        }
                    }
                } else if (stripped.startsWith("players")) {
                    String rest = stripped.substring("players".length()).stripLeading();
                    if (rest.startsWith(":")) {
                        keyName = "players";
                        inline = rest.substring(1).strip();
                    }
                }
                if ("players".equals(keyName)) {
                    playersCount++;
                    if (playersCount > 1) {
                        // A repeated key makes SnakeYAML drop/override earlier content; never
                        // trust which block survived (its null leaves may differ).
                        return "duplicate players key";
                    }
                    // Judge and store the comment-stripped inline value, so
                    // "players: # comment" is seen as the empty block form it is, not as a
                    // non-empty inline value that bypasses the block check below.
                    String normalizedInline = stripTrailingComment(inline);
                    if (!normalizedInline.isEmpty()
                            && NULL_TOKEN.matcher(normalizedInline).find()) {
                        return "players is null";
                    }
                    if (normalizedInline.contains("{")
                            && FLOW_EMPTY_VALUE.matcher(normalizedInline).find()) {
                        return "null entry under players";
                    }
                    if (playersIndex < 0) {
                        playersIndex = i;
                        playersInline = normalizedInline;
                    }
                }
            }
        }
        if (!meaningful) {
            return null; // empty or comment-only file: a legitimate empty store
        }
        if (playersIndex < 0) {
            return "no players section in a non-empty store";
        }
        if (playersInline != null && !playersInline.isEmpty()) {
            // Inline nulls were already rejected during the scan above; a flow map or scalar
            // is left to the YAML section check in reload().
            return null;
        }
        // Block form: "players:" with nothing inline. Collect the meaningful indented lines.
        List<BlockLine> block = new ArrayList<>();
        for (int i = playersIndex + 1; i < lines.length; i++) {
            String line = lines[i];
            String stripped = line.strip();
            if (stripped.isEmpty() || stripped.startsWith("#")) {
                continue;
            }
            if (!Character.isWhitespace(line.charAt(0))) {
                break; // next top-level key: the players block ended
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
            return "players is null";
        }
        for (int i = 0; i < block.size(); i++) {
            BlockLine current = block.get(i);
            if (!current.valueAfterColon().isEmpty()) {
                // An inline null ("<uuid>: null", "cash-visible: ~", a flow-map null inside
                // "{cash-visible: null}") is dropped by SnakeYAML exactly like a valueless
                // line, so it must fail closed here instead of silently publishing that player.
                if (NULL_TOKEN.matcher(current.valueAfterColon()).find()) {
                    return "null entry under players";
                }
                // An empty flow value ("{cash-visible:}" / "{cash-visible: }") is likewise a
                // present null that SnakeYAML drops, publishing that player by default.
                if (current.valueAfterColon().contains("{")
                        && FLOW_EMPTY_VALUE.matcher(current.valueAfterColon()).find()) {
                    return "null entry under players";
                }
                continue;
            }
            boolean hasChild =
                    i + 1 < block.size() && block.get(i + 1).indent() > current.indent();
            if (!hasChild) {
                return "null entry under players";
            }
        }
        return null;
    }

    private static String stripTrailingComment(String value) {
        int comment = value.indexOf(" #");
        String trimmed = comment >= 0 ? value.substring(0, comment).strip() : value.strip();
        return trimmed.startsWith("#") ? "" : trimmed;
    }

    /** True when the value must be masked. A degraded store hides everyone. */
    public boolean cashHidden(UUID playerId) {
        if (playerId == null) {
            return true;
        }
        State current = state;
        if (current.degraded()) {
            return true;
        }
        return Boolean.FALSE.equals(current.cashVisible().get(playerId));
    }

    public boolean cashVisible(UUID playerId) {
        return !cashHidden(playerId);
    }

    public boolean degraded() {
        return state.degraded();
    }

    /** Persists an explicit opt-out (or opt-in). Returns false when the write failed. */
    public synchronized boolean setCashVisible(UUID playerId, boolean visible) {
        Objects.requireNonNull(playerId, "playerId");
        Map<UUID, Boolean> next = new HashMap<>(state.cashVisible());
        next.put(playerId, visible);
        state = new State(Map.copyOf(next), state.degraded());
        return save();
    }

    public Path file() {
        return file;
    }

    private boolean save() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().setHeader(
                        java.util.List.of(
                                "B-134 TAB privacy. Cash is public unless 'cash-visible: false'.",
                                "A corrupt file hides every value until it is repaired."));
        Map<UUID, Boolean> snapshot = state.cashVisible();
        for (Map.Entry<UUID, Boolean> entry : snapshot.entrySet()) {
            yaml.set("players." + entry.getKey() + "." + CASH_KEY, entry.getValue());
        }
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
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
            return true;
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.WARNING, "Failed to save " + FILE_NAME, ex);
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // best effort
            }
            return false;
        }
    }
}
