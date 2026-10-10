package dev.fugu.companion.client.media;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/** Parses Paper `/media session` file or click-to-copy session body. */
public final class MediaSessionParse {
    public record Session(String gatewayUrl, String token, String playerIdOrEmpty) {}

    private MediaSessionParse() {}

    public static Optional<Session> parse(String body) {
        if (body == null || body.isBlank()) {
            return Optional.empty();
        }
        String gateway = null;
        String token = null;
        String player = "";
        for (String line : body.replace("\r\n", "\n").split("\n")) {
            String t = line.trim();
            if (t.startsWith("gateway=")) {
                gateway = t.substring("gateway=".length()).trim();
            } else if (t.startsWith("token=")) {
                token = t.substring("token=".length()).trim();
            } else if (t.startsWith("player=")) {
                player = t.substring("player=".length()).trim();
            }
        }
        if (gateway == null || gateway.isBlank() || token == null || token.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new Session(gateway, token, player));
    }

    public static Optional<Session> parseFile(Path path) throws java.io.IOException {
        if (path == null || !Files.isRegularFile(path)) {
            return Optional.empty();
        }
        return parse(Files.readString(path, StandardCharsets.UTF_8));
    }
}
