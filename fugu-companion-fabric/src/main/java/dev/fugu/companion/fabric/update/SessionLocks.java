package dev.fugu.companion.fabric.update;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Properties;

/**
 * セッションロック（updateDir の親/sessions/*.lock、Properties: pid, gameDir）の走査。
 * 自親 PID 以外で生存中かつ同一 gameDir のセッションがあれば適用を保留する。
 *
 * <p>走査は fail-closed: IO 例外・読取不能/壊れたロックファイル・生存判定の例外は
 * 「別セッションが生存中」とみなして保留側へ倒す。無視/削除してよいのは、PID と gameDir が
 * 読み取れて死んだと確認できたロックのみである。</p>
 */
public final class SessionLocks {
    @FunctionalInterface
    public interface AliveChecker {
        boolean isAlive(long pid);
    }

    private SessionLocks() {
    }

    public static AliveChecker processHandleChecker() {
        return pid -> ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    public static Path sessionsDir(Path updateDir) {
        Path absolute = updateDir.toAbsolutePath().normalize();
        Path parent = absolute.getParent();
        return (parent == null ? absolute : parent).resolve("sessions");
    }

    public static boolean hasOtherLiveSession(Path updateDir, long parentPid, Path gameDir, AliveChecker checker) {
        Objects.requireNonNull(updateDir, "updateDir");
        Objects.requireNonNull(gameDir, "gameDir");
        Objects.requireNonNull(checker, "checker");
        Path sessions = sessionsDir(updateDir);
        if (!Files.exists(sessions)) {
            return false;
        }
        if (!Files.isDirectory(sessions)) {
            // sessions として読めない状態は fail-closed（保留）
            return true;
        }
        String targetGameDir = normalizeGameDir(gameDir.toString());
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(sessions, "*.lock")) {
            for (Path lockFile : stream) {
                if (!Files.isRegularFile(lockFile)) {
                    // *.lock の名を持つ通常ファイルでないものは壊れたロックとして保留
                    return true;
                }
                Properties properties;
                try {
                    properties = PropertiesFiles.load(lockFile);
                } catch (IOException | RuntimeException e) {
                    return true;
                }
                long pid;
                try {
                    pid = Long.parseLong(properties.getProperty("pid", "").trim());
                } catch (NumberFormatException e) {
                    return true;
                }
                if (pid <= 0) {
                    return true;
                }
                if (pid == parentPid) {
                    continue;
                }
                String lockGameDir = properties.getProperty("gameDir", "");
                if (lockGameDir.isBlank()) {
                    return true;
                }
                if (!normalizeGameDir(lockGameDir).equalsIgnoreCase(targetGameDir)) {
                    continue;
                }
                boolean alive;
                try {
                    alive = checker.isAlive(pid);
                } catch (RuntimeException e) {
                    return true;
                }
                if (alive) {
                    return true;
                }
                // 死んだと確認できたロックのみ無視/削除する
                try {
                    Files.deleteIfExists(lockFile);
                } catch (IOException ignored) {
                    // dead lock cleanup is best effort
                }
            }
        } catch (IOException | RuntimeException e) {
            return true;
        }
        return false;
    }

    public static boolean hasOtherLiveSession(Path updateDir, long parentPid, Path gameDir) {
        return hasOtherLiveSession(updateDir, parentPid, gameDir, processHandleChecker());
    }

    static String normalizeGameDir(String value) {
        try {
            return Path.of(value.trim()).toAbsolutePath().normalize().toString();
        } catch (RuntimeException e) {
            return value.trim();
        }
    }
}
