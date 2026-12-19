package dev.fugu.companion.fabric.update;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.function.Predicate;

/** 直接再起動失敗時のフォールバック（autojoin.properties と公式ランチャー探索）。 */
public final class LauncherFallback {
    public static final long AUTOJOIN_TTL_MS = 600_000L;
    public static final String EXPLORER_FALLBACK_URI =
            "shell:AppsFolder\\Microsoft.4297127D64EC6_8wekyb3d8bbwe!Minecraft";

    private LauncherFallback() {
    }

    public static Optional<Path> findLauncherExe(Map<String, String> env, Predicate<Path> exists) {
        if (env == null || exists == null) {
            return Optional.empty();
        }
        String[] keys = {"ProgramFiles(x86)", "ProgramFiles", "LOCALAPPDATA"};
        for (String key : keys) {
            String base = env.get(key);
            if (base == null || base.isBlank()) {
                continue;
            }
            Path candidate = Path.of(base, "Minecraft Launcher", "MinecraftLauncher.exe");
            if (exists.test(candidate)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    public static List<String> fallbackCommand(Map<String, String> env, Predicate<Path> exists) {
        Optional<Path> launcher = findLauncherExe(env, exists);
        if (launcher.isPresent()) {
            return List.of(launcher.get().toString());
        }
        return List.of("explorer.exe", EXPLORER_FALLBACK_URI);
    }

    public static List<String> fallbackCommand() {
        return fallbackCommand(System.getenv(), path -> Files.exists(path));
    }

    /**
     * &lt;gameDir&gt;/config/fugu-companion/autojoin.properties を原子的更新で書く。
     * 書き込みは Properties.store(OutputStream, ...) 形式（ISO-8859-1 + \\u エスケープ）に揃え、
     * Lane1 が InputStream で読み取る方式と一致させる（日本語 serverName も往復可能）。
     */
    public static Path writeAutoJoin(Path gameDir, String server, String name, long nowEpochMs) throws IOException {
        String resolvedName = name == null || name.isBlank() ? server : name;
        Path target = gameDir.resolve(Path.of("config", "fugu-companion", "autojoin.properties"));
        Properties properties = new Properties();
        properties.setProperty("server", server);
        properties.setProperty("name", resolvedName);
        properties.setProperty("expiresAtEpochMs", Long.toString(nowEpochMs + AUTOJOIN_TTL_MS));
        PropertiesFiles.storeAtomic(target, properties);
        return target;
    }
}
