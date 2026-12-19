package dev.fugu.companion.fabric.update;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

/**
 * job.properties（mod → helper、秘密なし）のパースと検証。
 * キー契約は設計メモ §2.3 を厳守する。
 * updateDir/stateFile/logFile/gameDir/modsDir と patch.oldPath（非空時）は絶対パス必須とし、
 * 同一 filename / oldPath の重複は拒否する。
 *
 * <p>残余リスク（B-P3-8）: job.properties のパス群は「同一ユーザーの mod が書いた」ことを
 * 前提に信頼する。書き込み権限を持つローカル主体がパスを差し替えた場合を完全には防げないため、
 * ヘルパーは絶対パス必須・URL/SHA/サイズ二重検証で影響範囲を限定する。</p>
 */
public record UpdateJob(
        String version,
        Path updateDir,
        Path stateFile,
        Path logFile,
        long parentPid,
        long parentStartEpochMs,
        Path gameDir,
        Path modsDir,
        List<Patch> patches) {

    public static final int MAX_PATCH_COUNT = 100;

    public UpdateJob {
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(updateDir, "updateDir");
        Objects.requireNonNull(stateFile, "stateFile");
        Objects.requireNonNull(logFile, "logFile");
        Objects.requireNonNull(gameDir, "gameDir");
        Objects.requireNonNull(modsDir, "modsDir");
        patches = List.copyOf(Objects.requireNonNull(patches, "patches"));
    }

    /** 1 パッチ分の適用対象。oldPath は無ければ null。 */
    public record Patch(int index, Path oldPath, String filename, String url, String sha256, long sizeBytes) {
        public Patch {
            Objects.requireNonNull(filename, "filename");
            Objects.requireNonNull(url, "url");
            Objects.requireNonNull(sha256, "sha256");
        }
    }

    public long totalBytes() {
        long total = 0;
        for (Patch patch : patches) {
            total += patch.sizeBytes();
        }
        return total;
    }

    public static UpdateJob load(Path jobPath) throws IOException {
        return parse(PropertiesFiles.load(jobPath));
    }

    public static UpdateJob parse(Properties properties) throws IOException {
        try {
            String version = required(properties, "version");
            if (containsControl(version)) {
                throw new IllegalArgumentException("invalid job");
            }
            Path updateDir = requireAbsolute(Path.of(required(properties, "updateDir")));
            Path stateFile = requireAbsolute(Path.of(required(properties, "stateFile")));
            Path logFile = requireAbsolute(Path.of(required(properties, "logFile")));
            long parentPid = parseLong(required(properties, "parentPid"));
            if (parentPid <= 0) {
                throw new IllegalArgumentException("invalid job");
            }
            String startText = optional(properties, "parentStartEpochMs");
            long parentStartEpochMs = startText.isEmpty() ? 0L : parseLong(startText);
            if (parentStartEpochMs < 0) {
                throw new IllegalArgumentException("invalid job");
            }
            Path gameDir = requireAbsolute(Path.of(required(properties, "gameDir")));
            Path modsDir = requireAbsolute(Path.of(required(properties, "modsDir")));
            int patchCount = parseInt(required(properties, "patchCount"));
            if (patchCount < 1 || patchCount > MAX_PATCH_COUNT) {
                throw new IllegalArgumentException("invalid job");
            }
            List<Patch> patches = new ArrayList<>(patchCount);
            Set<String> seenFilenames = new HashSet<>();
            Set<String> seenOldPaths = new HashSet<>();
            for (int i = 0; i < patchCount; i++) {
                String prefix = "patch." + i + ".";
                String filename = required(properties, prefix + "filename");
                String url = required(properties, prefix + "url");
                String sha256 = SelfUpdatePolicy.normalizeSha256(required(properties, prefix + "sha256"));
                long sizeBytes = parseLong(required(properties, prefix + "sizeBytes"));
                SelfUpdatePolicy.validatePatch(filename, url, sha256, sizeBytes);
                if (!seenFilenames.add(filename.toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("invalid job");
                }
                String oldText = optional(properties, prefix + "oldPath");
                Path oldPath = oldText.isEmpty() ? null : requireAbsolute(Path.of(oldText));
                if (oldPath != null
                        && !seenOldPaths.add(oldPath.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("invalid job");
                }
                patches.add(new Patch(i, oldPath, filename, url, sha256, sizeBytes));
            }
            return new UpdateJob(version, updateDir, stateFile, logFile, parentPid, parentStartEpochMs,
                    gameDir, modsDir, patches);
        } catch (RuntimeException e) {
            // 値は例外メッセージへ含めない（秘密・パス等を漏らさない）。
            throw new IOException("invalid job");
        }
    }

    private static Path requireAbsolute(Path path) {
        if (!path.isAbsolute()) {
            throw new IllegalArgumentException("invalid job");
        }
        return path;
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("invalid job");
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

    private static int parseInt(String value) {
        return Integer.parseInt(value.trim());
    }

    private static boolean containsControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }
}
