package dev.fugu.companion.fabric.update;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;
import java.util.function.LongSupplier;

/** state.properties（helper → mod、秘密なし）の保持と原子的書き込み。 */
public record UpdateState(
        String phase,
        String version,
        long downloadedBytes,
        long totalBytes,
        String message,
        long updatedAtEpochMs) {

    public enum Phase {
        DOWNLOADING("downloading"),
        READY("ready"),
        WAITING_EXIT("waiting_exit"),
        APPLYING("applying"),
        APPLIED("applied"),
        LAUNCHING("launching"),
        FALLBACK_LAUNCHER("fallback_launcher"),
        ERROR("error");

        private final String value;

        Phase(String value) {
            this.value = value;
        }

        public String value() {
            return value;
        }

        public static Phase fromValue(String value) {
            for (Phase phase : values()) {
                if (phase.value.equals(value)) {
                    return phase;
                }
            }
            throw new IllegalArgumentException("unknown phase");
        }
    }

    public UpdateState {
        Objects.requireNonNull(phase, "phase");
        version = version == null ? "" : version;
        message = message == null ? "" : message;
    }

    public static UpdateState read(Path stateFile) throws IOException {
        Properties properties = PropertiesFiles.load(stateFile);
        try {
            String phase = required(properties, "phase");
            Phase.fromValue(phase);
            return new UpdateState(
                    phase,
                    optional(properties, "version"),
                    parseLong(required(properties, "downloadedBytes")),
                    parseLong(required(properties, "totalBytes")),
                    optional(properties, "message"),
                    parseLong(required(properties, "updatedAtEpochMs")));
        } catch (RuntimeException e) {
            throw new IOException("invalid state");
        }
    }

    static String sanitizeMessage(String message) {
        if (message == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(Math.min(message.length(), 200));
        for (int i = 0; i < message.length() && out.length() < 200; i++) {
            char c = message.charAt(i);
            out.append(Character.isISOControl(c) ? ' ' : c);
        }
        return out.toString().trim();
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("invalid state");
        }
        return value.trim();
    }

    private static String optional(Properties properties, String key) {
        String value = properties.getProperty(key);
        return value == null ? "" : value.trim();
    }

    private static long parseLong(String value) {
        return Long.parseLong(value.trim());
    }

    /** stateFile へ temp + 原子的 move でこまめに書き込むライタ。 */
    public static final class Writer {
        private final Path stateFile;
        private final String version;
        private final LongSupplier clockMillis;

        public Writer(Path stateFile, String version, LongSupplier clockMillis) {
            this.stateFile = Objects.requireNonNull(stateFile, "stateFile");
            this.version = sanitizeMessage(version == null ? "" : version);
            this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis");
        }

        public Writer(Path stateFile, String version) {
            this(stateFile, version, System::currentTimeMillis);
        }

        public synchronized UpdateState write(String phase, long downloadedBytes, long totalBytes, String message)
                throws IOException {
            Phase.fromValue(phase);
            UpdateState state = new UpdateState(
                    phase.toLowerCase(Locale.ROOT),
                    version,
                    downloadedBytes,
                    totalBytes,
                    sanitizeMessage(message),
                    clockMillis.getAsLong());
            Properties properties = new Properties();
            properties.setProperty("phase", state.phase());
            properties.setProperty("version", state.version());
            properties.setProperty("downloadedBytes", Long.toString(state.downloadedBytes()));
            properties.setProperty("totalBytes", Long.toString(state.totalBytes()));
            properties.setProperty("message", state.message());
            properties.setProperty("updatedAtEpochMs", Long.toString(state.updatedAtEpochMs()));
            PropertiesFiles.storeAtomic(stateFile, properties);
            return state;
        }
    }
}
