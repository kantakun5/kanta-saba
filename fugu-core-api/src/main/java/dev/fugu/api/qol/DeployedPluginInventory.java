package dev.fugu.api.qol;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Pure-Java inventory of deployed plugin JARs (B-243a section 1.4/1.6, layer 1 of the 6-layer SPI
 * verification).
 *
 * <p>{@link #scan(Path, List, boolean, Function)} walks {@code pluginsDir} plus already-extracted
 * {@code --add-plugin} JARs, reading {@code paper-plugin.yml} (preferred) or {@code plugin.yml}
 * from each JAR with strict UTF-8 decoding ({@link CodingErrorAction#REPORT}). The descriptor
 * parser is injected so the Paper runtime can supply a {@code YamlConfiguration}-backed parser
 * while the pure-Java overload uses the strict-subset parser {@link #parseStrictSubsetYaml}. Both
 * {@code name} and any {@code provides} entries are normalized with {@link Locale#ROOT}; successful
 * results are cached thread-safely by {@code (realPath, size, mtimeNanos, parserIdentity)} - the
 * parser identity (fixed marker for the built-in parser, {@code (parser class, identityHashCode)}
 * for injected parsers) keeps strict-parser and injected-parser scans from contaminating each
 * other, failures are never cached, and the cache is capped at {@value #MAX_SCAN_CACHE_ENTRIES}
 * entries. Descriptor entries larger than 256 KiB are rejected as unreadable (zip-bomb defence).
 *
 * <p>Corrupt JARs, invalid UTF-8 and invalid descriptors are recorded in {@link #unreadableJars()}
 * and never silently dropped, so callers fail closed to {@code UNKNOWN} instead of asserting
 * {@code NOT_INSTALLED}.
 */
public final class DeployedPluginInventory {

    /** Descriptor metadata: plugin {@code name} plus optional {@code provides} aliases, lower-cased. */
    public record PluginDescriptorMeta(String name, List<String> provides) {
        public PluginDescriptorMeta {
            name = name == null ? "" : name.strip().toLowerCase(Locale.ROOT);
            provides =
                    provides == null
                            ? List.of()
                            : List.copyOf(
                                    provides.stream()
                                            .filter(Objects::nonNull)
                                            .map(p -> p.strip().toLowerCase(Locale.ROOT))
                                            .filter(p -> !p.isEmpty())
                                            .toList());
        }
    }

    /**
     * Result of {@code --add-plugin} argv extraction.
     *
     * @param known whether the launching arguments were fully understood; {@code false} means the
     *     caller must fail closed to {@code UNKNOWN} and never assert {@code NOT_INSTALLED}
     * @param paths extracted JAR paths (existing paths, plus a nonexistent single candidate when
     *     {@code known == false})
     */
    public record AddPluginArgs(boolean known, List<Path> paths) {
        public AddPluginArgs {
            paths = paths == null ? List.of() : List.copyOf(paths.stream().filter(Objects::nonNull).toList());
        }

        public static AddPluginArgs unknown() {
            return new AddPluginArgs(false, List.of());
        }
    }

    /** Maximum descriptor entry size accepted from a JAR (256 KiB). */
    private static final int MAX_DESCRIPTOR_BYTES = 256 * 1024;

    /** Upper bound of the static scan cache; cleared wholesale once reached. */
    private static final int MAX_SCAN_CACHE_ENTRIES = 1024;

    /** Fixed parser for the built-in strict-subset parser so its cache identity is stable. */
    private static final Function<String, Optional<PluginDescriptorMeta>> BUILTIN_PARSER =
            DeployedPluginInventory::parseStrictSubsetYaml;

    /** Parser identity dimension: parser class plus {@link System#identityHashCode(Object)}. */
    private record ParserIdentity(String parserClassName, int identityHashCode) {}

    private static final ParserIdentity BUILTIN_PARSER_IDENTITY =
            new ParserIdentity("builtin-strict-subset-yaml", 0);

    private record CacheKey(
            Path realPath, long size, long mtimeNanos, ParserIdentity parserIdentity) {}

    private record CacheValue(Optional<PluginDescriptorMeta> meta) {}

    private static final ConcurrentHashMap<CacheKey, CacheValue> CACHE = new ConcurrentHashMap<>();

    private static ParserIdentity parserIdentity(
            Function<String, Optional<PluginDescriptorMeta>> parser) {
        if (parser == BUILTIN_PARSER) {
            return BUILTIN_PARSER_IDENTITY;
        }
        return new ParserIdentity(parser.getClass().getName(), System.identityHashCode(parser));
    }

    private static boolean isJarPath(Path path) {
        return path != null
                && path.getFileName() != null
                && path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar");
    }

    private final Set<String> deployedNames;
    private final List<Path> unreadableJars;
    private final boolean addPluginArgsKnown;
    private final Map<String, Path> jarByName;

    private DeployedPluginInventory(
            Set<String> deployedNames,
            List<Path> unreadableJars,
            boolean addPluginArgsKnown,
            Map<String, Path> jarByName) {
        this.deployedNames =
                deployedNames == null
                        ? Set.of()
                        : Collections.unmodifiableSet(
                                new LinkedHashSet<>(
                                        deployedNames.stream()
                                                .map(QolKnownProtectedPlugins::normalize)
                                                .filter(name -> !name.isEmpty())
                                                .sorted()
                                                .toList()));
        this.unreadableJars =
                unreadableJars == null
                        ? List.of()
                        : List.copyOf(unreadableJars.stream().filter(Objects::nonNull).toList());
        this.addPluginArgsKnown = addPluginArgsKnown;
        Map<String, Path> jarByNameCopy = new LinkedHashMap<>();
        if (jarByName != null) {
            jarByName.forEach(
                    (name, path) -> {
                        String normalized = QolKnownProtectedPlugins.normalize(name);
                        if (!normalized.isEmpty() && path != null) {
                            jarByNameCopy.put(normalized, path);
                        }
                    });
        }
        this.jarByName = Collections.unmodifiableMap(jarByNameCopy);
    }

    /** Lower-case ({@code Locale.ROOT}) normalized deployed plugin names, including {@code provides}. */
    public Set<String> deployedNames() {
        return deployedNames;
    }

    /** JARs that could not be read as a valid descriptor, in discovery order. */
    public List<Path> unreadableJars() {
        return unreadableJars;
    }

    public boolean hasUnreadableJars() {
        return !unreadableJars.isEmpty();
    }

    /** Whether the {@code --add-plugin} launching arguments were fully understood. */
    public boolean addPluginArgsKnown() {
        return addPluginArgsKnown;
    }

    /** Case-insensitive ({@code Locale.ROOT}) membership check against {@link #deployedNames()}. */
    public boolean isDeployed(String name) {
        return deployedNames.contains(QolKnownProtectedPlugins.normalize(name));
    }

    /**
     * JAR providing the given (case-insensitive) plugin name or {@code provides} alias. An exact
     * {@code name} match wins over a {@code provides} alias.
     */
    public Optional<Path> jarPathFor(String name) {
        return Optional.ofNullable(jarByName.get(QolKnownProtectedPlugins.normalize(name)));
    }

    /** Drops every cached descriptor. Primarily for tests; production rescans key on file stats. */
    public static void clearScanCache() {
        CACHE.clear();
    }

    static int scanCacheSize() {
        return CACHE.size();
    }

    /**
     * Scans {@code pluginsDir} plus already-extracted {@code --add-plugin} JARs using the injected
     * {@code yamlDescriptorParser} (a {@code null} parser falls back to {@link #parseStrictSubsetYaml}).
     * A nonexistent extra path, or a {@code null} path element, forces {@code addPluginArgsKnown}
     * to {@code false} in the result.
     */
    public static DeployedPluginInventory scan(
            Path pluginsDir,
            List<Path> addPluginPaths,
            boolean addPluginArgsKnown,
            Function<String, Optional<PluginDescriptorMeta>> yamlDescriptorParser) {
        Function<String, Optional<PluginDescriptorMeta>> parser =
                yamlDescriptorParser == null ? BUILTIN_PARSER : yamlDescriptorParser;
        List<Path> unreadable = new ArrayList<>();
        Map<Path, Path> jarsByRealPath = new LinkedHashMap<>();
        if (pluginsDir != null) {
            if (Files.isDirectory(pluginsDir)) {
                try (var stream = Files.list(pluginsDir)) {
                    stream.filter(path -> Files.isRegularFile(path) && isJarPath(path))
                            .sorted()
                            .forEach(path -> jarsByRealPath.putIfAbsent(dedupeKey(path), path));
                } catch (IOException | UncheckedIOException ex) {
                    unreadable.add(pluginsDir);
                }
            } else {
                unreadable.add(pluginsDir);
            }
        }
        // A null pluginsDir can never prove that no plugin is deployed: fail closed.
        boolean argsKnown = addPluginArgsKnown && pluginsDir != null;
        if (addPluginPaths != null) {
            for (Path extra : addPluginPaths) {
                if (extra == null) {
                    argsKnown = false;
                    continue;
                }
                if (!Files.isRegularFile(extra) || !isJarPath(extra)) {
                    argsKnown = false;
                }
                jarsByRealPath.putIfAbsent(dedupeKey(extra), extra);
            }
        }
        Set<String> deployed = new LinkedHashSet<>();
        Map<String, Path> exactJarByName = new LinkedHashMap<>();
        Map<String, Path> providesJarByName = new LinkedHashMap<>();
        for (Path jar : jarsByRealPath.values()) {
            Optional<PluginDescriptorMeta> meta = readDescriptorCached(jar, parser);
            if (meta.isEmpty() || meta.get().name().isBlank()) {
                unreadable.add(jar);
                continue;
            }
            deployed.add(meta.get().name());
            exactJarByName.putIfAbsent(meta.get().name(), jar);
            for (String provided : meta.get().provides()) {
                deployed.add(provided);
                providesJarByName.putIfAbsent(provided, jar);
            }
        }
        Map<String, Path> jarByName = new LinkedHashMap<>(providesJarByName);
        jarByName.putAll(exactJarByName);
        return new DeployedPluginInventory(deployed, unreadable, argsKnown, jarByName);
    }

    /** Pure-Java overload using the built-in strict-subset YAML parser. */
    public static DeployedPluginInventory scan(
            Path pluginsDir, List<Path> addPluginPaths, boolean addPluginArgsKnown) {
        return scan(pluginsDir, addPluginPaths, addPluginArgsKnown, BUILTIN_PARSER);
    }

    private static Path dedupeKey(Path path) {
        try {
            return Files.exists(path) ? path.toRealPath() : path.toAbsolutePath().normalize();
        } catch (IOException ex) {
            return path.toAbsolutePath().normalize();
        }
    }

    private static CacheKey cacheKey(
            Path jar, Function<String, Optional<PluginDescriptorMeta>> parser) {
        try {
            boolean exists = Files.exists(jar);
            Path real = exists ? jar.toRealPath() : jar.toAbsolutePath().normalize();
            long size = exists ? Files.size(jar) : -1L;
            long mtimeNanos = exists ? Files.getLastModifiedTime(jar).to(TimeUnit.NANOSECONDS) : -1L;
            return new CacheKey(real, size, mtimeNanos, parserIdentity(parser));
        } catch (IOException ex) {
            return null;
        }
    }

    private static Optional<PluginDescriptorMeta> readDescriptorCached(
            Path jar, Function<String, Optional<PluginDescriptorMeta>> parser) {
        CacheKey key = cacheKey(jar, parser);
        if (key != null) {
            CacheValue hit = CACHE.get(key);
            if (hit != null) {
                return hit.meta();
            }
        }
        Optional<PluginDescriptorMeta> value = readDescriptor(jar, parser);
        // Only successful results are cached: a transient IO failure, a parser exception or an
        // empty parse must be retried on the next scan instead of poisoning the cache.
        if (key != null && value.isPresent()) {
            if (CACHE.size() >= MAX_SCAN_CACHE_ENTRIES) {
                CACHE.clear();
            }
            CACHE.put(key, new CacheValue(value));
        }
        return value;
    }

    private static Optional<PluginDescriptorMeta> readDescriptor(
            Path jar, Function<String, Optional<PluginDescriptorMeta>> parser) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry entry = zip.getEntry("paper-plugin.yml");
            if (entry == null) {
                entry = zip.getEntry("plugin.yml");
            }
            if (entry == null) {
                return Optional.empty();
            }
            if (entry.getSize() > MAX_DESCRIPTOR_BYTES) {
                return Optional.empty();
            }
            byte[] bytes;
            try (InputStream in = zip.getInputStream(entry)) {
                bytes = in.readNBytes(MAX_DESCRIPTOR_BYTES + 1);
            }
            if (bytes.length > MAX_DESCRIPTOR_BYTES) {
                return Optional.empty();
            }
            String text = decodeStrictUtf8(bytes);
            if (text == null) {
                return Optional.empty();
            }
            Optional<PluginDescriptorMeta> parsed;
            try {
                parsed = parser.apply(text);
            } catch (RuntimeException ex) {
                return Optional.empty();
            }
            if (parsed == null || parsed.isEmpty() || parsed.get().name().isBlank()) {
                return Optional.empty();
            }
            return parsed;
        } catch (IOException | RuntimeException ex) {
            return Optional.empty();
        }
    }

    private static String decodeStrictUtf8(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        int offset =
                bytes.length >= 3
                                && (bytes[0] & 0xFF) == 0xEF
                                && (bytes[1] & 0xFF) == 0xBB
                                && (bytes[2] & 0xFF) == 0xBF
                        ? 3
                        : 0;
        try {
            CharsetDecoder decoder =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT);
            return decoder.decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
    }

    /**
     * Strict-subset descriptor parser (pure Java, no YAML library): a top-level {@code name:}
     * scalar plus an optional {@code provides:} single-level list (block {@code - <scalar>} lines
     * or inline {@code [...]}) are the only accepted forms. A UTF-8 BOM is stripped and
     * blank/comment lines are ignored.
     *
     * <p>Everything else is rejected with {@link Optional#empty()}: anchors/aliases ({@code &} /
     * {@code *}) anywhere in a plain scalar, block scalars ({@code |} / {@code >}),
     * explicit keys ({@code ?}), document markers ({@code ---}), duplicate {@code name:} (or {@code
     * provides:}), empty values, unknown top-level keys, tab indentation (including a tab after
     * leading spaces), a colon not followed by a blank or end-of-line ({@code name:Foo}), unknown
     * double-quote escapes (only {@code \\}, {@code \"}, {@code \n}, {@code \r}, {@code \t} are
     * allowed), plain {@code null}/{@code ~}/{@code true}/{@code false} scalars (case-insensitive),
     * and improperly nested content.
     */
    public static Optional<PluginDescriptorMeta> parseStrictSubsetYaml(String content) {
        if (content == null) {
            return Optional.empty();
        }
        String text = content.startsWith("\uFEFF") ? content.substring(1) : content;
        String name = null;
        List<String> provides = new ArrayList<>();
        boolean seenProvides = false;
        boolean inProvides = false;
        boolean providesBlockHasItem = false;
        for (String rawLine : text.split("\\R", -1)) {
            // Any tab inside the leading indentation run (even after spaces) is rejected.
            int leadingEnd = 0;
            while (leadingEnd < rawLine.length()
                    && (rawLine.charAt(leadingEnd) == ' ' || rawLine.charAt(leadingEnd) == '\t')) {
                leadingEnd++;
            }
            if (rawLine.substring(0, leadingEnd).indexOf('\t') >= 0) {
                return Optional.empty();
            }
            String stripped = rawLine.strip();
            if (stripped.isEmpty() || stripped.startsWith("#")) {
                continue;
            }
            if (stripped.equals("---")
                    || stripped.startsWith("--- ")
                    || stripped.startsWith("---\t")
                    || stripped.equals("...")) {
                return Optional.empty();
            }
            if (stripped.startsWith("?")) {
                return Optional.empty();
            }
            boolean indented = rawLine.startsWith(" ");
            if (inProvides) {
                if (indented || stripped.startsWith("-")) {
                    // Only single-level "- <scalar>" items may appear inside a provides block.
                    if (!stripped.startsWith("- ") && !stripped.startsWith("-\t")) {
                        return Optional.empty();
                    }
                    String item = parseScalar(stripped.substring(1).trim());
                    if (item == null || item.isEmpty()) {
                        return Optional.empty();
                    }
                    provides.add(item);
                    providesBlockHasItem = true;
                    continue;
                }
                if (!providesBlockHasItem) {
                    return Optional.empty();
                }
                inProvides = false;
            } else if (indented) {
                return Optional.empty();
            }
            int colon = findTopLevelColon(stripped);
            if (colon < 0) {
                return Optional.empty();
            }
            String key = stripped.substring(0, colon).trim();
            String value = stripped.substring(colon + 1);
            // The colon must be followed by a blank (space/tab) or end-of-line: "name:Foo" is out.
            if (!value.isEmpty() && value.charAt(0) != ' ' && value.charAt(0) != '\t') {
                return Optional.empty();
            }
            if ("name".equals(key)) {
                if (name != null) {
                    return Optional.empty();
                }
                String parsed = parseScalar(value);
                if (parsed == null || parsed.isEmpty()) {
                    return Optional.empty();
                }
                name = parsed;
            } else if ("provides".equals(key)) {
                if (seenProvides) {
                    return Optional.empty();
                }
                seenProvides = true;
                String inline = stripTrailingComment(value.strip());
                if (inline.isEmpty()) {
                    inProvides = true;
                    providesBlockHasItem = false;
                    continue;
                }
                if (!inline.startsWith("[") || !inline.endsWith("]")) {
                    return Optional.empty();
                }
                String inside = inline.substring(1, inline.length() - 1).strip();
                if (!inside.isEmpty()) {
                    for (String part : splitFlowItems(inside)) {
                        String item = parseScalar(part);
                        if (item == null || item.isEmpty()) {
                            return Optional.empty();
                        }
                        provides.add(item);
                    }
                }
            } else {
                return Optional.empty();
            }
        }
        if (inProvides && !providesBlockHasItem) {
            return Optional.empty();
        }
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new PluginDescriptorMeta(name, provides));
    }

    private static int findTopLevelColon(String line) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inDouble && c == '\\') {
                i++;
            } else if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (c == ':' && !inSingle && !inDouble) {
                return i;
            }
        }
        return -1;
    }

    private static String stripTrailingComment(String value) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (inDouble && c == '\\') {
                i++;
            } else if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (c == '#'
                    && !inSingle
                    && !inDouble
                    && (i == 0 || Character.isWhitespace(value.charAt(i - 1)))) {
                return value.substring(0, i).strip();
            }
        }
        return value;
    }

    private static List<String> splitFlowItems(String inside) {
        List<String> parts = new ArrayList<>();
        boolean inSingle = false;
        boolean inDouble = false;
        int start = 0;
        for (int i = 0; i < inside.length(); i++) {
            char c = inside.charAt(i);
            if (inDouble && c == '\\') {
                i++;
            } else if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (c == ',' && !inSingle && !inDouble) {
                parts.add(inside.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(inside.substring(start));
        return parts;
    }

    /** Returns {@code null} for out-of-subset scalars and {@code ""} for an empty scalar. */
    private static String parseScalar(String raw) {
        if (raw == null) {
            return null;
        }
        String value = stripTrailingComment(raw.strip());
        if (value.isEmpty()) {
            return "";
        }
        char first = value.charAt(0);
        if (first == '&'
                || first == '*'
                || first == '|'
                || first == '>'
                || first == '?'
                || first == '!'
                || first == '%'
                || first == '@'
                || first == '`'
                || first == '['
                || first == '{'
                || first == ']'
                || first == '}') {
            return null;
        }
        if (value.equals("---") || value.startsWith("--- ") || value.startsWith("- ")) {
            return null;
        }
        if (first == '\'') {
            if (value.length() < 2 || value.charAt(value.length() - 1) != '\'') {
                return null;
            }
            return value.substring(1, value.length() - 1).replace("''", "'");
        }
        if (first == '"') {
            if (value.length() < 2 || value.charAt(value.length() - 1) != '"') {
                return null;
            }
            String inside = value.substring(1, value.length() - 1);
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < inside.length(); i++) {
                char c = inside.charAt(i);
                if (c == '\\' && i + 1 < inside.length()) {
                    char next = inside.charAt(++i);
                    switch (next) {
                        case 'n' -> out.append('\n');
                        case 't' -> out.append('\t');
                        case 'r' -> out.append('\r');
                        case '"' -> out.append('"');
                        case '\\' -> out.append('\\');
                        // Only backslash-backslash, backslash-quote, \n, \r and \t are in the
                        // strict subset; any other escape (unicode, hex, ...) is rejected.
                        default -> {
                            return null;
                        }
                    }
                } else if (c == '"' || c == '\\') {
                    return null;
                } else {
                    out.append(c);
                }
            }
            return out.toString();
        }
        // Plain (unquoted) YAML scalars: reject anchors/aliases anywhere in the scalar
        // (for example a trailing "&anchor" or "*alias") and plain null/boolean spellings,
        // which must never be accepted as a plugin name / provides entry.
        if (value.indexOf('&') >= 0 || value.indexOf('*') >= 0) {
            return null;
        }
        String lowerPlain = value.toLowerCase(Locale.ROOT);
        if (lowerPlain.equals("null")
                || lowerPlain.equals("~")
                || lowerPlain.equals("true")
                || lowerPlain.equals("false")) {
            return null;
        }
        if (value.contains(": ") || value.contains(":\t") || value.endsWith(":")) {
            return null;
        }
        return value;
    }

    /**
     * Windows {@code CommandLineToArgvW}-style tokenization (quote/backslash rules): an even run
     * of backslashes before a quote emits half the backslashes and toggles quoting, an odd run
     * emits a literal quote. An unclosed quote yields {@link Optional#empty()}.
     */
    public static Optional<List<String>> tokenizeCommandLine(String commandLine) {
        if (commandLine == null) {
            return Optional.empty();
        }
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        boolean hasToken = false;
        int i = 0;
        while (i < commandLine.length()) {
            char c = commandLine.charAt(i);
            if (c == '\\') {
                int slashes = 0;
                while (i < commandLine.length() && commandLine.charAt(i) == '\\') {
                    slashes++;
                    i++;
                }
                if (i < commandLine.length() && commandLine.charAt(i) == '"') {
                    for (int s = 0; s < slashes / 2; s++) {
                        current.append('\\');
                    }
                    if (slashes % 2 == 1) {
                        current.append('"');
                    } else {
                        inQuotes = !inQuotes;
                    }
                    hasToken = true;
                    i++;
                } else {
                    current.append("\\".repeat(slashes));
                    hasToken = true;
                }
                continue;
            }
            if (c == '"') {
                inQuotes = !inQuotes;
                hasToken = true;
                i++;
                continue;
            }
            if (!inQuotes && Character.isWhitespace(c)) {
                if (hasToken) {
                    tokens.add(current.toString());
                    current.setLength(0);
                    hasToken = false;
                }
                i++;
                continue;
            }
            current.append(c);
            hasToken = true;
            i++;
        }
        if (inQuotes) {
            return Optional.empty();
        }
        if (hasToken) {
            tokens.add(current.toString());
        }
        return Optional.of(tokens);
    }

    /** Extracts {@code --add-plugin} paths from an already-tokenized argv (single route). */
    public static AddPluginArgs extractAddPluginArgs(List<String> argv) {
        return extractFromTokens(argv);
    }

    /**
     * Resolves {@code --add-plugin} arguments through the 3 routes in order: process arguments,
     * then the raw command line ({@code CommandLineToArgvW} tokenization), then
     * {@code sun.java.command}. The first usable route decides the result; an unclosed quote,
     * an empty {@code --add-plugin=} value, an {@link InvalidPathException}, or an extracted path
     * that does not exist on disk yields {@code known == false} immediately (fail-closed), so
     * callers must never assert {@code NOT_INSTALLED} from such a result.
     */
    public static AddPluginArgs extractAddPluginArgs(
            String[] processHandleArgs, String processHandleCommandLine, String sunJavaCommand) {
        if (processHandleArgs != null && processHandleArgs.length > 0) {
            return extractFromTokens(Arrays.asList(processHandleArgs));
        }
        if (processHandleCommandLine != null && !processHandleCommandLine.isBlank()) {
            Optional<List<String>> tokens = tokenizeCommandLine(processHandleCommandLine);
            if (tokens.isEmpty()) {
                return AddPluginArgs.unknown();
            }
            return extractFromTokens(tokens.get());
        }
        if (sunJavaCommand != null && !sunJavaCommand.isBlank()) {
            Optional<List<String>> tokens = tokenizeCommandLine(sunJavaCommand);
            if (tokens.isEmpty()) {
                return AddPluginArgs.unknown();
            }
            return extractFromTokens(tokens.get());
        }
        return AddPluginArgs.unknown();
    }

    /** Default route: {@link ProcessHandle#current()} {@code info()} with {@code sun.java.command} fallback. */
    public static AddPluginArgs extractAddPluginArgs() {
        try {
            ProcessHandle.Info info = ProcessHandle.current().info();
            String[] arguments = info.arguments().orElse(null);
            String commandLine = info.commandLine().orElse(null);
            return extractAddPluginArgs(arguments, commandLine, System.getProperty("sun.java.command"));
        } catch (RuntimeException ex) {
            return AddPluginArgs.unknown();
        }
    }

    /** Alias of {@link #extractAddPluginArgs()}. */
    public static AddPluginArgs extractAddPluginArgsFromCurrentProcess() {
        return extractAddPluginArgs();
    }

    private static AddPluginArgs extractFromTokens(List<String> argv) {
        if (argv == null) {
            return AddPluginArgs.unknown();
        }
        List<Path> paths = new ArrayList<>();
        boolean known = true;
        for (int i = 0; i < argv.size(); i++) {
            String arg = argv.get(i);
            if (arg == null) {
                known = false;
                continue;
            }
            if ("--".equals(arg)) {
                break;
            }
            // An @argfile may carry further options we cannot see: fail closed.
            if (arg.startsWith("@")) {
                known = false;
                continue;
            }
            // -P=..., -P<path> and any other "-P..." form are not the separated "-P" flag.
            if (arg.startsWith("-P") && !"-P".equals(arg)) {
                known = false;
                continue;
            }
            boolean separated =
                    "--add-plugin".equals(arg) || "--add-plugins".equals(arg) || "-P".equals(arg);
            boolean inline =
                    arg.startsWith("--add-plugin=") || arg.startsWith("--add-plugins=");
            // Any other "--add-plugin*" spelling is unrecognized: fail closed, consume nothing.
            if (!separated && !inline && arg.startsWith("--add-plugin")) {
                known = false;
                continue;
            }
            String value = null;
            boolean isFlag = false;
            if (separated) {
                isFlag = true;
                if (i + 1 >= argv.size() || argv.get(i + 1) == null || argv.get(i + 1).isBlank()) {
                    known = false;
                } else if (argv.get(i + 1).startsWith("-") || argv.get(i + 1).startsWith("@")) {
                    // Next token looks like another option (e.g. "--") or an @argfile: do not
                    // consume it as a path value.
                    known = false;
                } else {
                    value = argv.get(++i);
                }
            } else if (inline) {
                isFlag = true;
                int prefix =
                        arg.startsWith("--add-plugins=")
                                ? "--add-plugins=".length()
                                : "--add-plugin=".length();
                value = arg.substring(prefix);
                if (value.isBlank()) {
                    known = false;
                    value = null;
                }
            }
            if (isFlag && value != null && !addExtractedPaths(value, paths)) {
                known = false;
            }
        }
        return new AddPluginArgs(known, paths);
    }

    /**
     * Adds one {@code --add-plugin} value (possibly {@code ;}/{@code ,}-separated) to {@code paths}.
     *
     * @return {@code false} (fail-closed) if any element is blank, unparsable, not a regular file,
     *     or lacks a {@code .jar} extension; a single bad candidate is still recorded in {@code
     *     paths} so callers can surface it as unreadable
     */
    private static boolean addExtractedPaths(String value, List<Path> paths) {
        if (value.contains(";") || value.contains(",")) {
            boolean known = true;
            for (String part : value.split("[;,]", -1)) {
                String element = part.strip();
                if (element.isEmpty()) {
                    known = false;
                    continue;
                }
                Path parsed = tryPath(element);
                if (parsed == null) {
                    known = false;
                } else if (Files.isRegularFile(parsed) && isJarPath(parsed)) {
                    paths.add(parsed);
                } else {
                    known = false;
                }
            }
            return known;
        }
        Path candidate = tryPath(value);
        if (candidate == null) {
            return false;
        }
        if (Files.isRegularFile(candidate) && isJarPath(candidate)) {
            paths.add(candidate);
            return true;
        }
        paths.add(candidate);
        return false;
    }

    private static Path tryPath(String value) {
        try {
            return Path.of(value);
        } catch (InvalidPathException ex) {
            return null;
        }
    }

    @Override
    public String toString() {
        return "DeployedPluginInventory[deployed="
                + deployedNames.size()
                + ", unreadable="
                + unreadableJars.size()
                + ", addPluginArgsKnown="
                + addPluginArgsKnown
                + "]";
    }
}
