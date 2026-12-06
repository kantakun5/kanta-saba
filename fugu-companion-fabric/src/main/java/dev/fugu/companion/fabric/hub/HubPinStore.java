package dev.fugu.companion.fabric.hub;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

/** Atomic persistence for locally pinned {@code /menu} entry IDs. */
public final class HubPinStore {
    public static final int MAX_PINS = 16;
    public static final String FILE_NAME = "fugu-companion-hub.properties";
    private static final String KEY_CUSTOMIZED = "customized";
    private static final String KEY_PINS = "pins";

    public record PinConfig(List<String> pinnedIds, boolean customized) {
        public PinConfig {
            pinnedIds = sanitizeIds(pinnedIds);
        }
    }

    private HubPinStore() {}

    public static Path configFile(Path gameDir) {
        Path base = gameDir == null ? Path.of(".") : gameDir;
        return base.resolve("config").resolve(FILE_NAME);
    }

    public static PinConfig load(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return new PinConfig(List.of(), false);
        }
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException | IllegalArgumentException ex) {
            return new PinConfig(List.of(), false);
        }
        boolean customized = Boolean.parseBoolean(props.getProperty(KEY_CUSTOMIZED, "false").trim());
        String rawPins = props.getProperty(KEY_PINS, "");
        List<String> parsed = new ArrayList<>();
        if (!rawPins.isBlank()) {
            for (String token : rawPins.split(",")) {
                String trimmed = token.trim();
                if (!trimmed.isEmpty()) {
                    parsed.add(trimmed);
                }
            }
        }
        return new PinConfig(parsed, customized);
    }

    public static void save(Path file, List<String> pinnedIds, boolean customized) throws IOException {
        if (file == null) {
            return;
        }
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        List<String> sanitized = sanitizeIds(pinnedIds);
        Properties props = new Properties();
        props.setProperty(KEY_CUSTOMIZED, Boolean.toString(customized));
        props.setProperty(KEY_PINS, String.join(",", sanitized));

        Path dir = parent != null ? parent : Path.of(".");
        Path temp = Files.createTempFile(dir, "fugu-companion-hub-", ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                props.store(writer, "Fugu Companion Hub Pins");
            }
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public static List<String> sanitizeIds(List<String> rawIds) {
        if (rawIds == null || rawIds.isEmpty()) {
            return List.of();
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String id : rawIds) {
            if (id == null) {
                continue;
            }
            String trimmed = id.trim();
            if (HubProtocolClient.isValidEntryId(trimmed)) {
                unique.add(trimmed);
                if (unique.size() >= MAX_PINS) {
                    break;
                }
            }
        }
        return List.copyOf(unique);
    }
}
