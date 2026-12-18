package dev.fugu.tv.config;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Evidence file separation under {@code <stage>/evidence/<dir>/} (harness boots)
 * with atomic temp-write + force + read-back SHA-256 verification before rename.
 * Standalone boots write only under {@code plugins/FuguTv/runtime-receipts/}.
 */
public final class EvidenceReceipts {

    private static final Pattern STRING_FIELD = Pattern.compile("\"([^\"]+)\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern BOOL_FIELD = Pattern.compile("\"([^\"]+)\"\\s*:\\s*(true|false)");
    private static final Pattern INT_FIELD = Pattern.compile("\"([^\"]+)\"\\s*:\\s*(-?\\d+)");

    private EvidenceReceipts() {}

    public static Path bootIdentityPath(Path evidenceDir, String label, String launchNonce) {
        return evidenceDir.resolve("boot-identity-" + label + "-" + launchNonce + ".json");
    }

    public static Path shutdownPreparePath(Path evidenceDir, String label, String bootInstanceId) {
        return evidenceDir.resolve("shutdown-prepare-" + label + "-" + bootInstanceId + ".json");
    }

    public static Path shutdownUnexpectedPath(Path evidenceDir, String label, String bootInstanceId) {
        return evidenceDir.resolve("shutdown-unexpected-" + label + "-" + bootInstanceId + ".json");
    }

    public static Path shutdownDisableNotePath(Path evidenceDir, String label, String bootInstanceId) {
        return evidenceDir.resolve("shutdown-disable-note-" + label + "-" + bootInstanceId + ".json");
    }

    /** Writes {@code target.tmp}, forces, reads back + verifies SHA-256, then atomically renames. Returns SHA-256 hex. */
    public static String writeAtomicJson(Path target, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        String expected = sha256Hex(bytes);
        Files.createDirectories(target.getParent());
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ch.write(ByteBuffer.wrap(bytes));
            ch.force(true);
        }
        byte[] readBack = Files.readAllBytes(tmp);
        if (!sha256Hex(readBack).equals(expected)) {
            Files.deleteIfExists(tmp);
            throw new IOException("Evidence read-back SHA-256 mismatch for " + target);
        }
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return expected;
    }

    public static String sha256Hex(Path file) throws IOException {
        return sha256Hex(Files.readAllBytes(file));
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String toJson(Map<String, Object> fields) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : fields.entrySet()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append('"').append(escape(e.getKey())).append("\": ");
            Object v = e.getValue();
            if (v == null || v instanceof Number || v instanceof Boolean) {
                sb.append(v == null ? "null" : v);
            } else {
                sb.append('"').append(escape(String.valueOf(v))).append('"');
            }
        }
        return sb.append("}").toString();
    }

    public static Map<String, Object> ordered(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    public static String escape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    public static Map<String, String> parseStrings(String json) {
        Map<String, String> out = new LinkedHashMap<>();
        if (json == null) {
            return out;
        }
        Matcher m = STRING_FIELD.matcher(json);
        while (m.find()) {
            out.put(m.group(1), m.group(2));
        }
        return out;
    }

    public static Map<String, Boolean> parseBooleans(String json) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        if (json == null) {
            return out;
        }
        Matcher m = BOOL_FIELD.matcher(json);
        while (m.find()) {
            out.put(m.group(1), Boolean.parseBoolean(m.group(2)));
        }
        return out;
    }

    public static Map<String, Long> parseLongs(String json) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (json == null) {
            return out;
        }
        Matcher m = INT_FIELD.matcher(json);
        while (m.find()) {
            try {
                out.put(m.group(1), Long.parseLong(m.group(2)));
            } catch (NumberFormatException ignored) {
                // keep other fields
            }
        }
        return out;
    }

    public static boolean hasKey(String json, String key) {
        return json != null && Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:").matcher(json).find();
    }
}
