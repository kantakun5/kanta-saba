package dev.fugu.map.gateway.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Fail-Closed secret file loader for {@code fugu-map-gateway}.
 *
 * <p>Secret contents are never included in exception messages or log output.
 * Never reads {@code media-gateway.secret} (TCB separation).
 */
public final class SecretLoader {
    public static final int MAX_SECRET_FILE_BYTES = 4096;
    public static final int MIN_TEXT_SECRET_LENGTH = 16;
    public static final int MIN_COOKIE_KEY_BYTES = 32;
    public static final int MIN_UNIQUE_CHARS = 8;

    private static final Set<String> EXACT_WEAK_TOKENS = Set.of(
            "dev", "secret", "changeme", "placeholder", "replaceme",
            "example", "todo", "dummy", "testsecret", "default", "password");
    private static final Set<String> WEAK_SUBSTRINGS = Set.of(
            "changeme", "placeholder", "replaceme", "example", "dummy", "testsecret");
    private static final Set<String> WEAK_BOUNDARY_TOKENS = Set.of("dev", "todo");

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private SecretLoader() {}

    /**
     * Reads a text secret from the first line of {@code file}, trimming UTF-8 BOM and whitespace.
     *
     * @throws IllegalStateException if the file is missing, oversized, unreadable, blank, or contains control chars
     */
    public static String loadTextSecret(Path file, String label) {
        Objects.requireNonNull(file, "file");
        String name = (label == null || label.isBlank()) ? "secret" : label;
        try {
            if (!Files.isRegularFile(file)) {
                throw new IllegalStateException(name + " file does not exist (fail-closed): " + file);
            }
            long size = Files.size(file);
            if (size > MAX_SECRET_FILE_BYTES) {
                throw new IllegalStateException(name + " file exceeds " + MAX_SECRET_FILE_BYTES + " bytes: " + file);
            }
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            String value = firstLineTrimmed(raw);
            if (value.isEmpty()) {
                throw new IllegalStateException(name + " file is empty (fail-closed): " + file);
            }
            if (!isPrintableAscii(value)) {
                throw new IllegalStateException(name + " contains non-printable characters (fail-closed): " + file);
            }
            return value;
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new IllegalStateException("failed to read " + name + " file (fail-closed): " + file, ex);
        }
    }

    /**
     * Reads cookie signing secret bytes from {@code file} (trimmed first line UTF-8 bytes).
     * Enforces at least {@value #MIN_COOKIE_KEY_BYTES} bytes.
     */
    public static byte[] loadCookieSigningSecret(Path file) {
        String text = loadTextSecret(file, "cookie-signing.secret");
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_COOKIE_KEY_BYTES) {
            throw new IllegalStateException(
                    "cookie-signing.secret must be at least " + MIN_COOKIE_KEY_BYTES + " bytes (fail-closed)");
        }
        return bytes;
    }

    /**
     * Loads a text secret in production (fail-closed) or creates a 32-byte random hex secret in dev if absent.
     */
    public static String loadOrCreateTextSecret(Path file, boolean production, String label) {
        Objects.requireNonNull(file, "file");
        if (Files.isRegularFile(file)) {
            String loaded = loadTextSecret(file, label);
            if (production && isWeakTextSecret(loaded)) {
                throw new IllegalStateException(label + " is missing or too weak for production (fail-closed)");
            }
            if (!production && loaded.length() >= MIN_TEXT_SECRET_LENGTH) {
                return loaded;
            }
            if (production) {
                return loaded;
            }
        } else if (production) {
            throw new IllegalStateException(label + " file does not exist in production (fail-closed): " + file);
        }
        return generateAndWriteHexSecret(file, 32, label);
    }

    /**
     * Loads cookie signing key bytes in production (fail-closed) or generates a 32-byte hex key (64 bytes) in dev.
     */
    public static byte[] loadOrCreateCookieSigningSecret(Path file, boolean production) {
        Objects.requireNonNull(file, "file");
        if (Files.isRegularFile(file)) {
            byte[] loaded = loadCookieSigningSecret(file);
            if (production && isWeakSecretBytes(loaded)) {
                throw new IllegalStateException("cookie-signing.secret is too weak for production (fail-closed)");
            }
            return loaded;
        }
        if (production) {
            throw new IllegalStateException("cookie-signing.secret file does not exist in production (fail-closed): " + file);
        }
        return generateAndWriteHexSecret(file, 32, "cookie-signing.secret").getBytes(StandardCharsets.UTF_8);
    }

    public static boolean isWeakTextSecret(String value) {
        return isWeakSecretText(value);
    }

    public static boolean isWeakSecretText(String value) {
        if (value == null) {
            return true;
        }
        String trimmed = value.trim();
        if (trimmed.length() < MIN_TEXT_SECRET_LENGTH) {
            return true;
        }
        if (distinctCharCount(trimmed) < MIN_UNIQUE_CHARS) {
            return true;
        }
        return hasWeakPlaceholderPattern(trimmed);
    }

    public static boolean isWeakSecretBytes(byte[] bytes) {
        if (bytes == null || bytes.length < MIN_COOKIE_KEY_BYTES) {
            return true;
        }
        if (distinctByteCount(bytes) < MIN_UNIQUE_CHARS) {
            return true;
        }
        String asText = new String(bytes, StandardCharsets.UTF_8);
        String trimmed = asText.trim();
        if (isPrintableAscii(trimmed) && isWeakSecretText(trimmed)) {
            return true;
        }
        return hasWeakPlaceholderPattern(asText);
    }

    private static boolean hasWeakPlaceholderPattern(String raw) {
        String lower = raw.toLowerCase(Locale.ROOT);
        String collapsed = collapseSeparators(lower);
        if (EXACT_WEAK_TOKENS.contains(collapsed)) {
            return true;
        }
        for (String sub : WEAK_SUBSTRINGS) {
            if (collapsed.contains(sub)) {
                return true;
            }
        }
        StringBuilder token = new StringBuilder();
        for (int i = 0; i <= lower.length(); i++) {
            char c = i < lower.length() ? lower.charAt(i) : '\0';
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                token.append(c);
            } else if (token.length() > 0) {
                String word = token.toString();
                if (WEAK_BOUNDARY_TOKENS.contains(word)) {
                    return true;
                }
                token.setLength(0);
            }
        }
        return false;
    }

    private static String collapseSeparators(String lower) {
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static int distinctCharCount(String s) {
        java.util.HashSet<Integer> seen = new java.util.HashSet<>();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            seen.add(cp);
            if (seen.size() >= MIN_UNIQUE_CHARS) {
                return seen.size();
            }
            i += Character.charCount(cp);
        }
        return seen.size();
    }

    private static int distinctByteCount(byte[] bytes) {
        boolean[] seen = new boolean[256];
        int count = 0;
        for (byte b : bytes) {
            int idx = b & 0xFF;
            if (!seen[idx]) {
                seen[idx] = true;
                count++;
                if (count >= MIN_UNIQUE_CHARS) {
                    return count;
                }
            }
        }
        return count;
    }

    public static String generateHexSecret(int numRandomBytes) {
        if (numRandomBytes < 16) {
            throw new IllegalArgumentException("numRandomBytes must be >= 16");
        }
        byte[] buf = new byte[numRandomBytes];
        SECURE_RANDOM.nextBytes(buf);
        return HexFormat.of().formatHex(buf);
    }

    private static String generateAndWriteHexSecret(Path file, int numRandomBytes, String label) {
        String hex = generateHexSecret(numRandomBytes);
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(file, hex + System.lineSeparator(), StandardCharsets.UTF_8);
            return hex;
        } catch (IOException ex) {
            throw new IllegalStateException("failed to write dev " + label + " file: " + file, ex);
        }
    }

    static String firstLineTrimmed(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.startsWith("\uFEFF") ? raw.substring(1) : raw;
        int cut = text.length();
        int r = text.indexOf('\r');
        int n = text.indexOf('\n');
        if (r >= 0) {
            cut = Math.min(cut, r);
        }
        if (n >= 0) {
            cut = Math.min(cut, n);
        }
        return text.substring(0, cut).trim();
    }

    private static boolean isPrintableAscii(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                return false;
            }
        }
        return true;
    }
}
