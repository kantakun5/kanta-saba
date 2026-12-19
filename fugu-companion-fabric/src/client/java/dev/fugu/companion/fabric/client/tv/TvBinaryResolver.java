package dev.fugu.companion.fabric.client.tv;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Locates the local {@code yt-dlp} / {@code ffmpeg} executables used by
 * {@link TvMediaPlayer} (B-280). Search order: explicit environment variable
 * ({@code FUGU_TV_YTDLP} / {@code FUGU_TV_FFMPEG}), then
 * {@code %LOCALAPPDATA%\fugu-companion\bin}, then PATH. No download is
 * attempted. Every failure path returns null; this class never throws.
 */
public final class TvBinaryResolver {

    public record Resolution(Path path, String source) {
    }

    static final String SOURCE_ENV_YTDLP = "FUGU_TV_YTDLP";
    static final String SOURCE_ENV_FFMPEG = "FUGU_TV_FFMPEG";
    static final String SOURCE_LOCAL_APPDATA = "LOCALAPPDATA";
    static final String SOURCE_PATH = "PATH";

    private TvBinaryResolver() {
    }

    /** Resolves yt-dlp, or returns null when no usable executable is found. */
    public static Resolution resolveYtDlp() {
        return resolveFirst(
                System.getenv("FUGU_TV_YTDLP"),
                localAppDataBinDir(),
                System.getenv("PATH"),
                "yt-dlp",
                SOURCE_ENV_YTDLP);
    }

    /** Resolves ffmpeg, or returns null when no usable executable is found. */
    public static Resolution resolveFfmpeg() {
        return resolveFirst(
                System.getenv("FUGU_TV_FFMPEG"),
                localAppDataBinDir(),
                System.getenv("PATH"),
                "ffmpeg",
                SOURCE_ENV_FFMPEG);
    }

    static Path localAppDataBinDir() {
        try {
            String localAppData = System.getenv("LOCALAPPDATA");
            if (localAppData == null || localAppData.isBlank()) {
                return null;
            }
            return Path.of(localAppData).resolve("fugu-companion").resolve("bin");
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Pure resolution core used by the public entry points and by unit tests:
     * env value first, then the local bin directory, then each PATH entry.
     * Both {@code <name>.exe} and the bare {@code <name>} are tried (exe first).
     */
    static Resolution resolveFirst(String envValue, Path localBinDir, String pathValue,
            String exeName, String envSource) {
        // 1) Explicit environment variable (accepted when it names a regular file).
        if (envValue != null && !envValue.isBlank()) {
            try {
                Path candidate = Path.of(envValue.trim());
                if (isUsableFile(candidate)) {
                    return new Resolution(candidate.toAbsolutePath().normalize(), envSource);
                }
            } catch (Throwable ignored) {
                // fall through to the next source
            }
        }
        // 2) %LOCALAPPDATA%\fugu-companion\bin
        if (localBinDir != null) {
            Resolution found = findInDir(localBinDir, exeName, SOURCE_LOCAL_APPDATA);
            if (found != null) {
                return found;
            }
        }
        // 3) PATH entries, in order.
        if (pathValue != null && !pathValue.isBlank()) {
            for (String entry : pathValue.split(java.util.regex.Pattern.quote(File.pathSeparator), -1)) {
                String trimmed = entry == null ? "" : entry.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                try {
                    Resolution found = findInDir(Path.of(trimmed), exeName, SOURCE_PATH);
                    if (found != null) {
                        return found;
                    }
                } catch (Throwable ignored) {
                    // skip malformed PATH entries
                }
            }
        }
        return null;
    }

    private static Resolution findInDir(Path dir, String exeName, String source) {
        Path exe = dir.resolve(exeName + ".exe");
        if (isUsableFile(exe)) {
            return new Resolution(exe.toAbsolutePath().normalize(), source);
        }
        Path bare = dir.resolve(exeName);
        if (isUsableFile(bare)) {
            return new Resolution(bare.toAbsolutePath().normalize(), source);
        }
        return null;
    }

    static boolean isUsableFile(Path path) {
        try {
            if (path == null || !Files.isRegularFile(path)) {
                return false;
            }
            if (Files.isExecutable(path)) {
                return true;
            }
            // Windows reports plain .exe/.bat files as non-executable through some
            // providers, and the bare tool names are matched exactly by findInDir;
            // an explicitly named regular file is good enough here (a failed
            // process start is handled by the caller).
            String name = path.getFileName() == null ? "" : path.getFileName().toString();
            String lower = name.toLowerCase(Locale.ROOT);
            return lower.endsWith(".exe") || lower.endsWith(".bat") || lower.endsWith(".cmd")
                    || lower.equals("yt-dlp") || lower.equals("ffmpeg");
        } catch (Throwable ignored) {
            return false;
        }
    }
}
