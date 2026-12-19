package dev.fugu.companion.client.update;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.Properties;

/**
 * One-shot auto-join marker ({@code config/fugu-companion/autojoin.properties}).
 * Keys: {@code server}, {@code name}, {@code expiresAtEpochMs}. The helper writes it
 * with a 10 minute TTL; readers accept expiry strictly in the future and at most
 * 15 minutes ahead, so far-future or malformed values are rejected.
 */
public final class AutoJoinMarker {
    public static final long TTL_MS = 10L * 60 * 1000;
    public static final long MAX_FUTURE_MS = 15L * 60 * 1000;
    public static final int MAX_SERVER_LENGTH = 255;

    public record Marker(String server, String name, long expiresAtEpochMs) {
        public Marker {
            server = server == null ? "" : server.trim();
            name = name == null || name.isBlank() ? server : name.trim();
        }

        public boolean isValidAt(long nowEpochMs) {
            return AutoJoinMarker.isValid(server, name, expiresAtEpochMs, nowEpochMs);
        }

        public boolean isExpiredAt(long nowEpochMs) {
            return expiresAtEpochMs <= nowEpochMs;
        }
    }

    private AutoJoinMarker() {}

    public static Marker create(String server, String name, long nowEpochMs) {
        return new Marker(server, name, nowEpochMs + TTL_MS);
    }

    public static boolean isValid(String server, String name, long expiresAtEpochMs, long nowEpochMs) {
        if (!isValidServer(server)) {
            return false;
        }
        if (name != null && hasForbiddenChars(name)) {
            return false;
        }
        return expiresAtEpochMs > nowEpochMs
                && expiresAtEpochMs <= nowEpochMs + MAX_FUTURE_MS;
    }

    public static boolean isValidServer(String server) {
        if (server == null || server.isBlank() || server.length() > MAX_SERVER_LENGTH) {
            return false;
        }
        for (int i = 0; i < server.length(); i++) {
            char c = server.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasForbiddenChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isISOControl(c)) {
                return true;
            }
        }
        return false;
    }

    public static Properties toProperties(Marker marker) {
        Properties p = new Properties();
        if (marker == null) {
            return p;
        }
        p.setProperty("server", marker.server());
        p.setProperty("name", marker.name());
        p.setProperty("expiresAtEpochMs", Long.toString(marker.expiresAtEpochMs()));
        return p;
    }

    public static Optional<Marker> fromProperties(Properties props, long nowEpochMs) {
        if (props == null) {
            return Optional.empty();
        }
        String server = props.getProperty("server");
        String name = props.getProperty("name");
        String expiry = props.getProperty("expiresAtEpochMs");
        if (server == null || expiry == null) {
            return Optional.empty();
        }
        long expiresAt;
        try {
            expiresAt = Long.parseLong(expiry.trim());
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
        Marker marker = new Marker(server, name, expiresAt);
        return marker.isValidAt(nowEpochMs) ? Optional.of(marker) : Optional.empty();
    }

    public static Optional<Marker> parse(String content, long nowEpochMs) {
        if (content == null || content.isBlank()) {
            return Optional.empty();
        }
        Properties p = new Properties();
        try {
            p.load(new StringReader(content));
        } catch (IOException | IllegalArgumentException ex) {
            return Optional.empty();
        }
        return fromProperties(p, nowEpochMs);
    }

    public static Optional<Marker> read(Path file, long nowEpochMs) {
        if (file == null || !Files.isRegularFile(file)) {
            return Optional.empty();
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        } catch (IOException | IllegalArgumentException ex) {
            return Optional.empty();
        }
        return fromProperties(p, nowEpochMs);
    }

    public static void write(Path file, Marker marker) throws IOException {
        if (file == null || marker == null) {
            throw new IOException("autojoin marker path missing");
        }
        if (!marker.isValidAt(System.currentTimeMillis())) {
            throw new IOException("invalid autojoin marker");
        }
        Path target = file.toAbsolutePath().normalize();
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String baseName = target.getFileName() == null ? "autojoin.properties" : target.getFileName().toString();
        Path temp = null;
        try {
            temp = Files.createTempFile(parent, baseName + "-", ".tmp");
            try (OutputStream out = Files.newOutputStream(temp)) {
                toProperties(marker).store(out, "fugu autojoin (one-shot)");
            }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // best effort cleanup
                }
            }
        }
    }

    public static boolean delete(Path file) {
        if (file == null) {
            return false;
        }
        try {
            return Files.deleteIfExists(file);
        } catch (IOException ex) {
            return false;
        }
    }

    public static Path pathFor(Path gameDir) {
        return gameDir
                .resolve("config")
                .resolve("fugu-companion")
                .resolve("autojoin.properties");
    }
}
