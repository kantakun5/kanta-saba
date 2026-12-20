package dev.fugu.qol;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Pure-Java deployed-plugin inventory for Profile S (§1.6 layer 1): scans {@code paper-plugin.yml}
 * (preferred) / {@code plugin.yml} inside JARs with strict UTF-8 ({@code CodingErrorAction.REPORT})
 * and a strict-subset YAML descriptor parser, {@code Locale.ROOT} lower-case normalization, and a
 * {@code (realPath, size, mtimeNanos)} cache. Unreadable JARs are recorded, never dropped, so callers
 * fail closed to {@code UNKNOWN} instead of asserting {@code NOT_INSTALLED}.
 */
public final class QolStandaloneInventoryScanner {

    public record PluginDescriptorMeta(String name, List<String> provides) {
        public PluginDescriptorMeta {
            name = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
            provides = provides == null ? List.of() : List.copyOf(provides.stream().map(p -> p.trim().toLowerCase(Locale.ROOT)).filter(p -> !p.isEmpty()).toList());
        }
    }

    public record Inventory(Set<String> deployedNames, List<Path> unreadableJars, boolean addPluginArgsKnown) {
        public Inventory {
            deployedNames =
                    deployedNames == null
                            ? Set.of()
                            : Set.copyOf(
                                    deployedNames.stream()
                                            .filter(Objects::nonNull)
                                            .map(name -> name.trim().toLowerCase(Locale.ROOT))
                                            .filter(name -> !name.isEmpty())
                                            .collect(Collectors.toCollection(LinkedHashSet::new)));
            unreadableJars = unreadableJars == null ? List.of() : List.copyOf(unreadableJars);
        }

        public boolean isDeployed(String pluginName) {
            if (pluginName == null) {
                return false;
            }
            return deployedNames.contains(pluginName.trim().toLowerCase(Locale.ROOT));
        }

        public boolean hasUnreadableJars() {
            return !unreadableJars.isEmpty();
        }
    }

    public record AddPluginArgs(boolean known, List<Path> paths) {
        public AddPluginArgs {
            paths = paths == null ? List.of() : List.copyOf(paths);
        }
    }

    private record CacheKey(Path realPath, long size, long mtimeNanos) {}

    private record CacheValue(Optional<PluginDescriptorMeta> meta) {}

    private final ConcurrentHashMap<CacheKey, CacheValue> cache = new ConcurrentHashMap<>();

    /**
     * Scans {@code pluginsDir} plus already-extracted {@code --add-plugin} JARs. Callers must pass
     * the 3-route {@link #extractAddPluginArgs} result: there is deliberately no one-argument
     * overload that would assert {@code addPluginArgsKnown=true} without inspecting argv.
     */
    public Inventory scan(Path pluginsDir, List<Path> addPluginPaths, boolean addPluginArgsKnown) {
        Set<String> deployed = new LinkedHashSet<>();
        List<Path> unreadable = new ArrayList<>();
        List<Path> jars = new ArrayList<>();
        if (pluginsDir != null && Files.isDirectory(pluginsDir)) {
            try (var stream = Files.list(pluginsDir)) {
                stream.filter(p -> Files.isRegularFile(p) && p.getFileName() != null && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                        .sorted()
                        .forEach(jars::add);
            } catch (IOException ex) {
                unreadable.add(pluginsDir);
            }
        } else if (pluginsDir != null) {
            unreadable.add(pluginsDir);
        }
        if (addPluginPaths != null) {
            for (Path extra : addPluginPaths) {
                if (extra != null && !jars.contains(extra)) {
                    jars.add(extra);
                }
            }
        }
        boolean argsKnown = addPluginArgsKnown;
        if (addPluginPaths != null) {
            for (Path extra : addPluginPaths) {
                if (extra == null || Files.notExists(extra)) {
                    argsKnown = false;
                }
            }
        }
        for (Path jar : jars) {
            Optional<PluginDescriptorMeta> meta = readDescriptorCached(jar);
            if (meta.isEmpty()) {
                unreadable.add(jar);
                continue;
            }
            if (!meta.get().name().isEmpty()) {
                deployed.add(meta.get().name());
            }
            deployed.addAll(meta.get().provides());
        }
        return new Inventory(deployed, unreadable, argsKnown);
    }

    private Optional<PluginDescriptorMeta> readDescriptorCached(Path jar) {
        CacheKey key = cacheKey(jar);
        if (key != null) {
            CacheValue hit = cache.get(key);
            if (hit != null) {
                return hit.meta();
            }
        }
        Optional<PluginDescriptorMeta> value = readDescriptorRecord(jar);
        // Only successful reads are cached (DeployedPluginInventory parity): a failed descriptor
        // must be retried on the next scan instead of poisoning the cache.
        if (key != null && value.isPresent()) {
            if (cache.size() >= 1024) {
                cache.clear();
            }
            cache.put(key, new CacheValue(value));
        }
        return value;
    }

    private CacheKey cacheKey(Path jar) {
        try {
            Path real = Files.exists(jar) ? jar.toRealPath() : jar.toAbsolutePath().normalize();
            long size = Files.exists(jar) ? Files.size(jar) : -1L;
            long mtimeNanos = Files.exists(jar) ? Files.getLastModifiedTime(jar).to(TimeUnit.NANOSECONDS) : -1L;
            return new CacheKey(real, size, mtimeNanos);
        } catch (IOException ex) {
            return null;
        }
    }

    public Optional<PluginDescriptorMeta> readDescriptorRecord(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry entry = zip.getEntry("paper-plugin.yml");
            if (entry == null) {
                entry = zip.getEntry("plugin.yml");
            }
            if (entry == null) {
                return Optional.empty();
            }
            byte[] bytes;
            try (InputStream in = zip.getInputStream(entry)) {
                bytes = in.readAllBytes();
            }
            String text = decodeStrictUtf8(bytes);
            return text == null ? Optional.empty() : parseDescriptor(text);
        } catch (IOException | RuntimeException ex) {
            return Optional.empty();
        }
    }

    static String decodeStrictUtf8(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        // Strip a UTF-8 BOM.
        int offset = bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF ? 3 : 0;
        try {
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return decoder.decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
    }

    /**
     * Strict-subset descriptor parser: top-level {@code name:} scalar plus optional {@code provides:}
     * single-level list (block {@code - item} lines or inline {@code [a, b]}). Anchors, aliases,
     * block scalars, explicit keys, document markers, duplicate {@code name:} and empty values are
     * rejected (empty result), matching the plan's pure-Java test parser contract.
     */
    public static Optional<PluginDescriptorMeta> parseDescriptor(String yamlText) {
        if (yamlText == null) {
            return Optional.empty();
        }
        String name = null;
        List<String> provides = new ArrayList<>();
        boolean inProvides = false;
        for (String rawLine : yamlText.split("\\R", -1)) {
            String line = rawLine.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.equals("---") || line.startsWith("&") || line.startsWith("*") || line.startsWith("|") || line.startsWith(">") || line.startsWith("?")) {
                return Optional.empty();
            }
            if (inProvides && line.startsWith("-")) {
                String item = parseScalar(line.substring(1).trim());
                if (item == null) {
                    return Optional.empty();
                }
                if (!item.isEmpty()) {
                    provides.add(item);
                }
                continue;
            }
            inProvides = false;
            int colon = findTopLevelColon(line);
            if (colon < 0) {
                // Indented/nested content belongs to other sections; only top-level (column 0 in the
                // raw line) scalars matter, but a non-indented stray line means out-of-subset input.
                if (!rawLine.startsWith(" ") && !rawLine.startsWith("\t")) {
                    return Optional.empty();
                }
                continue;
            }
            String key = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            if (rawLine.startsWith(" ") || rawLine.startsWith("\t")) {
                continue; // nested value of an unrelated section
            }
            if ("name".equals(key)) {
                if (name != null) {
                    return Optional.empty(); // duplicate name:
                }
                String parsed = parseScalar(value);
                if (parsed == null || parsed.isEmpty()) {
                    return Optional.empty();
                }
                name = parsed;
            } else if ("provides".equals(key)) {
                if (value.isEmpty()) {
                    inProvides = true;
                    continue;
                }
                if (value.startsWith("[") && value.endsWith("]")) {
                    String inside = value.substring(1, Math.max(1, value.length() - 1)).trim();
                    if (!inside.isEmpty()) {
                        for (String part : inside.split(",", -1)) {
                            String item = parseScalar(part.trim());
                            if (item == null) {
                                return Optional.empty();
                            }
                            if (!item.isEmpty()) {
                                provides.add(item);
                            }
                        }
                    }
                } else {
                    return Optional.empty();
                }
            }
            // Other top-level keys are ignored (version, main, commands, ...).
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
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (c == ':' && !inSingle && !inDouble) {
                return i;
            }
        }
        return -1;
    }

    private static String parseScalar(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        // Strip a trailing comment for plain scalars only when separated by whitespace.
        if (!value.startsWith("\"") && !value.startsWith("'")) {
            int hash = value.indexOf(" #");
            if (hash >= 0) {
                value = value.substring(0, hash).trim();
            }
        }
        if (value.isEmpty()) {
            return "";
        }
        if (value.startsWith("&") || value.startsWith("*") || value.startsWith("|") || value.startsWith(">") || value.startsWith("?") || value.equals("---")) {
            return null;
        }
        if (value.length() >= 2 && value.charAt(0) == '\'' && value.charAt(value.length() - 1) == '\'') {
            return value.substring(1, value.length() - 1).replace("''", "'");
        }
        if (value.length() >= 2 && value.charAt(0) == '"' && value.charAt(value.length() - 1) == '"') {
            String inside = value.substring(1, value.length() - 1);
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < inside.length(); i++) {
                char c = inside.charAt(i);
                if (c == '\\' && i + 1 < inside.length()) {
                    char next = inside.charAt(++i);
                    switch (next) {
                        case 'n' -> out.append('\n');
                        case 't' -> out.append('\t');
                        case '"' -> out.append('"');
                        case '\\' -> out.append('\\');
                        default -> out.append(next);
                    }
                } else {
                    out.append(c);
                }
            }
            return out.toString();
        }
        if (value.startsWith("\"") || value.startsWith("'")) {
            return null; // unterminated quoted scalar
        }
        return value;
    }

    // ---- --add-plugin argv extraction (3 routes are resolved by the plugin; this is the pure core) ----

    /** Windows {@code CommandLineToArgvW}-style tokenization (quote/backslash rules). Unclosed quote -> empty. */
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
                    // Even number of backslashes before a quote: emit half, toggle quote.
                    // Odd: the quote is escaped and emitted literally.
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

    /**
     * Extracts {@code --add-plugin} / {@code --add-plugins=} / {@code -P} JAR paths. Any malformed
     * form (empty {@code =} value, missing value, quoted-path split, nonexistent extracted path)
     * yields {@code known=false} so callers must not assert NOT_INSTALLED.
     */
    public static AddPluginArgs extractAddPluginArgs(List<String> argv) {
        List<Path> paths = new ArrayList<>();
        boolean known = argv != null;
        if (argv == null) {
            return new AddPluginArgs(false, List.of());
        }
        for (int i = 0; i < argv.size(); i++) {
            String arg = argv.get(i);
            if (arg == null) {
                known = false;
                continue;
            }
            if ("--".equals(arg)) {
                break;
            }
            // An @argfile may carry further options we cannot see: fail closed (core parity).
            if (arg.startsWith("@")) {
                known = false;
                continue;
            }
            // -P<attached> / -P=<path> are not the separated "-P" flag: fail closed.
            if (arg.startsWith("-P") && !"-P".equals(arg)) {
                known = false;
                continue;
            }
            // Any other "--add-plugin*" spelling is unrecognized: fail closed, consume nothing.
            boolean separatedFlag =
                    "--add-plugin".equals(arg) || "--add-plugins".equals(arg) || "-P".equals(arg);
            boolean inlineFlag = arg.startsWith("--add-plugin=") || arg.startsWith("--add-plugins=");
            if (!separatedFlag && !inlineFlag && arg.startsWith("--add-plugin")) {
                known = false;
                continue;
            }
            String value = null;
            boolean isFlag = false;
            if (separatedFlag) {
                isFlag = true;
                if (i + 1 >= argv.size()
                        || argv.get(i + 1) == null
                        || argv.get(i + 1).isBlank()
                        || argv.get(i + 1).startsWith("-")
                        || argv.get(i + 1).startsWith("@")) {
                    // Missing value, or the next token looks like another option / @argfile:
                    // never consume it as a path value.
                    known = false;
                } else {
                    value = argv.get(++i);
                }
            } else if (arg.startsWith("--add-plugin=")) {
                isFlag = true;
                value = arg.substring("--add-plugin=".length());
                if (value.isBlank()) {
                    known = false;
                    value = null;
                }
            } else if (arg.startsWith("--add-plugins=")) {
                isFlag = true;
                value = arg.substring("--add-plugins=".length());
                if (value.isBlank()) {
                    known = false;
                    value = null;
                }
            }
            if (isFlag) {
                if (value != null) {
                    // Paper may accept a path-list separator on some launchers; treat ';'/',' inside
                    // an existing path literally first, then fall back to splitting.
                    Path candidate = tryPath(value);
                    if (candidate == null) {
                        known = false;
                    } else if (Files.exists(candidate)) {
                        paths.add(candidate);
                    } else {
                        String[] parts = value.split("[;,]", -1);
                        boolean splitOk = parts.length > 1;
                        if (splitOk) {
                            for (String part : parts) {
                                Path p = tryPath(part.trim());
                                if (p == null) {
                                    known = false;
                                } else if (Files.exists(p)) {
                                    paths.add(p);
                                } else {
                                    known = false;
                                }
                            }
                        } else {
                            known = false;
                            paths.add(candidate);
                        }
                    }
                }
            }
        }
        return new AddPluginArgs(known, paths);
    }

    private static Path tryPath(String value) {
        try {
            return Path.of(value);
        } catch (InvalidPathException ex) {
            return null; // caller flips addPluginArgsKnown=false (fail-closed, never throws)
        }
    }

    public int cacheSize() {
        return cache.size();
    }

    public void clearCache() {
        cache.clear();
    }

    static String normalize(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    static boolean isJar(Path path) {
        return path != null && path.getFileName() != null && path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar");
    }

    static Set<String> namesOf(Inventory inventory) {
        return inventory == null ? Set.of() : inventory.deployedNames();
    }

    static boolean containsName(Inventory inventory, String name) {
        return inventory != null && inventory.isDeployed(name);
    }

    @Override
    public String toString() {
        return "QolStandaloneInventoryScanner[cached=" + cacheSize() + "]";
    }
}
