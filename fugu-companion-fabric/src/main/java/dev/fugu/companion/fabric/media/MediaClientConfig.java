package dev.fugu.companion.fabric.media;

import dev.fugu.companion.client.media.MediaGatewaySetting;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** Pure-Java reader/writer for {@code config/fugu-companion/media.properties}. */
public final class MediaClientConfig {
    public static final String DEFAULT_TEMPLATE =
            """
            gateway=http://127.0.0.1:8787
            autoComplete=true
            autoDiscord=false
            # imageFolders は ; 区切り。空ならピクチャ、ダウンロード、デスクトップ、スクリーンショット
            imageFolders=
            # inlineThumbnails=false でチャットの小さい画像を出さない
            inlineThumbnails=true
            # サムネの最大枠（GUI 単位。GUI スケールを掛ける前の px）
            inlineThumbWidthPx=200
            inlineThumbHeightPx=72
            """;

    public record Settings(String gatewayUrl, boolean autoComplete, boolean autoDiscord) {
        public static Settings defaults() {
            return new Settings(MediaGatewaySetting.DEFAULT_GATEWAY, true, false);
        }
    }

    private MediaClientConfig() {}

    public static Path configFile(Path gameDirectory) {
        return gameDirectory.resolve("config").resolve("fugu-companion").resolve("media.properties");
    }

    public static Settings loadOrCreate(Path cfg) throws IOException {
        if (cfg == null) {
            return Settings.defaults();
        }
        if (cfg.getParent() != null) {
            Files.createDirectories(cfg.getParent());
        }
        if (!Files.isRegularFile(cfg)) {
            writeAtomic(cfg, DEFAULT_TEMPLATE);
        }
        Properties p = new Properties();
        try (var in = Files.newInputStream(cfg)) {
            p.load(in);
        }
        String gateway = p.getProperty("gateway", MediaGatewaySetting.DEFAULT_GATEWAY).trim();
        boolean autoComplete = Boolean.parseBoolean(p.getProperty("autoComplete", "true"));
        boolean autoDiscord = Boolean.parseBoolean(p.getProperty("autoDiscord", "false"));
        return new Settings(gateway, autoComplete, autoDiscord);
    }

    public static void saveAutoDiscord(Path cfg, boolean enabled) throws IOException {
        if (cfg == null) {
            return;
        }
        if (cfg.getParent() != null) {
            Files.createDirectories(cfg.getParent());
        }
        if (!Files.isRegularFile(cfg)) {
            writeAtomic(cfg, DEFAULT_TEMPLATE);
        }
        List<String> lines = Files.readAllLines(cfg, StandardCharsets.UTF_8);
        List<String> updated = new ArrayList<>(lines.size() + 1);
        boolean replaced = false;
        for (String line : lines) {
            String trimmed = line.trim();
            if (!replaced && !trimmed.startsWith("#") && !trimmed.startsWith("!") && matchesKey(trimmed, "autoDiscord")) {
                updated.add("autoDiscord=" + enabled);
                replaced = true;
            } else {
                updated.add(line);
            }
        }
        if (!replaced) {
            updated.add("autoDiscord=" + enabled);
        }
        writeAtomic(cfg, String.join("\n", updated) + "\n");
    }

    private static boolean matchesKey(String trimmedLine, String key) {
        if (!trimmedLine.startsWith(key)) {
            return false;
        }
        int pos = key.length();
        while (pos < trimmedLine.length() && Character.isWhitespace(trimmedLine.charAt(pos))) {
            pos++;
        }
        return pos < trimmedLine.length() && (trimmedLine.charAt(pos) == '=' || trimmedLine.charAt(pos) == ':');
    }

    private static void writeAtomic(Path cfg, String content) throws IOException {
        Path tmp = cfg.resolveSibling(cfg.getFileName() + ".tmp");
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, cfg, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) {
            Files.move(tmp, cfg, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
