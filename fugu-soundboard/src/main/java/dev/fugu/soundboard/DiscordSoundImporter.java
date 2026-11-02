package dev.fugu.soundboard;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;

/** Imports Discord guild/default soundboard sounds as Ogg files and rebuilds the pack. */
final class DiscordSoundImporter {
    private static final String API = "https://discord.com/api/v10";
    private static final String CDN = "https://cdn.discordapp.com/soundboard-sounds/";
    private static final long MAX_DOWNLOAD_BYTES = 2L * 1024L * 1024L;
    private static final int MAX_NAME = 64;

    private final FuguSoundboardPlugin plugin;
    private final AtomicBoolean running = new AtomicBoolean();

    DiscordSoundImporter(FuguSoundboardPlugin plugin) {
        this.plugin = plugin;
    }

    void importAsync(CommandSender sender) {
        DiscordImportSettings settings = plugin.discordSettings();
        if (settings == null) {
            sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.importFailed()));
            return;
        }
        if (settings.guildId().isBlank() && !settings.includeDefaultSounds()) {
            sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.importNoGuild()));
            return;
        }
        Path tokenPath;
        String token;
        try {
            tokenPath = tokenPath(settings);
            if (!Files.isRegularFile(tokenPath)) {
                sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.importNoToken()));
                return;
            }
            token = Files.readString(tokenPath).trim();
            token = normalizeToken(token);
        } catch (IOException | RuntimeException ex) {
            sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.importNoToken()));
            return;
        }
        if (token.isBlank()) {
            sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.importNoToken()));
            return;
        }
        if (!ffmpegLooksPresent(settings.ffmpegPath())) {
            sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.importNoFfmpeg()));
            return;
        }
        if (!running.compareAndSet(false, true)) {
            sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.importRunning()));
            return;
        }
        sender.sendMessage(SoundboardMessages.info(SoundboardTexts.importStarted()));
        String secret = token;
        CompletableFuture.runAsync(
                () -> {
                    try {
                        List<CustomSoundCatalog.Entry> imported = fetchAndConvert(settings, secret);
                        Bukkit.getScheduler()
                                .runTask(
                                        plugin,
                                        () -> finish(sender, imported));
                    } catch (Exception ex) {
                        String message = ex.getMessage() == null ? "" : ex.getMessage();
                        String shape = message.contains("401")
                                ? " tokenShape(" + tokenShape(secret) + ")"
                                : "";
                        plugin.getLogger()
                                .warning(
                                        "Discord sound import failed: "
                                                + ex.getClass().getSimpleName()
                                                + detail(ex)
                                                + shape);
                        Bukkit.getScheduler()
                                .runTask(
                                        plugin,
                                        () -> {
                                            try {
                                                sender.sendMessage(
                                                        SoundboardMessages.failure(
                                                                SoundboardTexts.importFailed()));
                                            } finally {
                                                running.set(false);
                                            }
                                        });
                    }
                });
    }

    private void finish(CommandSender sender, List<CustomSoundCatalog.Entry> imported) {
        try {
            if (imported.isEmpty()) {
                sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.importNoSounds()));
                return;
            }
            SoundboardRuntime runtime = plugin.runtime();
            CustomSoundCatalog catalog = runtime == null ? null : runtime.custom;
            if (catalog == null) {
                sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.importFailed()));
                return;
            }
            List<CustomSoundCatalog.Entry> next = new ArrayList<>();
            for (CustomSoundCatalog.Entry entry : catalog.entries()) {
                if (!entry.id().startsWith("discord_")) {
                    next.add(entry);
                }
            }
            next.addAll(imported);
            catalog.save(next);
            if (!plugin.reloadAll()) {
                sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.importFailed()));
                return;
            }
            sender.sendMessage(
                    SoundboardMessages.success(SoundboardTexts.importDone(imported.size())));
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .warning("Discord sound import save failed: " + ex.getClass().getSimpleName());
            sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.importFailed()));
        } finally {
            running.set(false);
        }
    }

    private List<CustomSoundCatalog.Entry> fetchAndConvert(
            DiscordImportSettings settings, String token) throws Exception {
        HttpClient client =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        List<CustomSoundCatalog.Entry> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (!settings.guildId().isBlank()) {
            fetchList(
                    client,
                    token,
                    API + "/guilds/" + settings.guildId() + "/soundboard-sounds",
                    "items",
                    settings,
                    result,
                    seen);
        }
        if (settings.includeDefaultSounds()) {
            fetchList(
                    client,
                    token,
                    API + "/soundboard-default-sounds",
                    "",
                    settings,
                    result,
                    seen);
        }
        return result;
    }

    private void fetchList(
            HttpClient client,
            String token,
            String url,
            String arrayField,
            DiscordImportSettings settings,
            List<CustomSoundCatalog.Entry> result,
            Set<String> seen)
            throws Exception {
        JsonElement root = getJson(client, token, url);
        JsonElement element =
                arrayField.isBlank() ? root : root.getAsJsonObject().get(arrayField);
        if (element == null || !element.isJsonArray()) {
            return;
        }
        JsonArray items = element.getAsJsonArray();
        Path folder = plugin.runtime().custom.folder();
        Files.createDirectories(folder);
        for (JsonElement raw : items) {
            if (result.size() >= settings.maxSounds()) {
                break;
            }
            if (!raw.isJsonObject()) {
                continue;
            }
            JsonObject item = raw.getAsJsonObject();
            String soundId = string(item, "sound_id");
            if (!validSoundId(soundId) || !seen.add(soundId)) {
                continue;
            }
            JsonElement available = item.get("available");
            if (available != null && available.isJsonPrimitive() && !available.getAsBoolean()) {
                continue;
            }
            String name = sanitizeName(string(item, "name"), soundId);
            String id = "discord_" + soundId;
            Path ogg = folder.resolve(id + ".ogg").normalize();
            if (!ogg.startsWith(folder)) {
                continue;
            }
            Path temp = Files.createTempFile(folder, "discord-", ".mp3");
            try {
                download(client, CDN + soundId, temp);
                convert(settings.ffmpegPath(), temp, ogg);
                if (!Files.isRegularFile(ogg) || Files.size(ogg) <= 0L) {
                    continue;
                }
            } catch (Exception ex) {
                plugin.getLogger()
                        .warning(
                                "Skipping Discord sound "
                                        + soundId
                                        + ": "
                                        + ex.getClass().getSimpleName()
                                        + detail(ex));
                Files.deleteIfExists(ogg);
                continue;
            } finally {
                Files.deleteIfExists(temp);
            }
            result.add(
                    new CustomSoundCatalog.Entry(
                            id, name, "Discord サウンドボード", ogg));
            Thread.sleep(250L);
        }
    }

    private static JsonElement getJson(HttpClient client, String token, String url)
            throws IOException, InterruptedException {
        HttpRequest request =
                HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(20))
                        .header("Authorization", "Bot " + token)
                        .header("User-Agent", "FuguSoundboard/1.0")
                        .GET()
                        .build();
        HttpResponse<String> response =
                client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("Discord API status " + response.statusCode() + discordError(response.body()));
        }
        return JsonParser.parseString(response.body());
    }

    /** Discord's error body is generic; it never contains the bot token. */
    private static String discordError(String body) {
        try {
            JsonObject error = JsonParser.parseString(body).getAsJsonObject();
            String code = error.has("code") ? error.get("code").getAsString() : "";
            String message = error.has("message") ? error.get("message").getAsString() : "";
            if (!code.isBlank() || !message.isBlank()) {
                return " code=" + code + " message=" + message;
            }
        } catch (RuntimeException ignored) {
            // not JSON
        }
        return "";
    }

    private static String detail(Throwable ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? "" : " (" + message + ")";
    }

    static String normalizeToken(String raw) {
        String token = raw == null ? "" : raw.replace("\uFEFF", "").trim();
        token = stripQuotes(token);
        token = token.replaceFirst("(?i)^(bot\\s*token|bot-token|token)\\s*:\\s*", "").trim();
        token = stripQuotes(token);
        if (token.regionMatches(true, 0, "Bot ", 0, 4)) {
            token = token.substring(4).trim();
        }
        return stripQuotes(token);
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1).trim();
            }
        }
        return value;
    }

    /** Length/shape only; never log the token itself. */
    static String tokenShape(String token) {
        int dots = 0;
        boolean whitespace = false;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c == '.') {
                dots++;
            }
            if (Character.isWhitespace(c)) {
                whitespace = true;
            }
        }
        return "length=" + token.length() + " dots=" + dots + " whitespace=" + whitespace;
    }

    private static void download(HttpClient client, String url, Path target)
            throws IOException, InterruptedException {
        HttpRequest request =
                HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(30))
                        .header("User-Agent", "FuguSoundboard/1.0")
                        .GET()
                        .build();
        HttpResponse<Path> response =
                client.send(
                        request,
                        HttpResponse.BodyHandlers.ofFile(
                                target,
                                StandardOpenOption.CREATE,
                                StandardOpenOption.TRUNCATE_EXISTING,
                                StandardOpenOption.WRITE));
        if (response.statusCode() != 200) {
            throw new IOException("Discord CDN status " + response.statusCode());
        }
        if (Files.size(target) > MAX_DOWNLOAD_BYTES) {
            throw new IOException("Discord sound is too large");
        }
    }

    private static void convert(String ffmpeg, Path input, Path output)
            throws IOException, InterruptedException {
        ProcessBuilder builder =
                new ProcessBuilder(
                        ffmpeg,
                        "-hide_banner",
                        "-loglevel",
                        "error",
                        "-y",
                        "-i",
                        input.toString(),
                        "-vn",
                        "-ac",
                        "1",
                        "-ar",
                        "44100",
                        "-c:a",
                        "libvorbis",
                        "-q:a",
                        "4",
                        output.toString());
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        Process process = builder.start();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException("ffmpeg timed out");
        }
        if (process.exitValue() != 0) {
            throw new IOException("ffmpeg exited " + process.exitValue());
        }
    }

    private Path tokenPath(DiscordImportSettings settings) {
        Path data = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
        Path raw = Path.of(settings.tokenFile());
        return (raw.isAbsolute() ? raw : data.resolve(raw)).normalize();
    }

    private static boolean ffmpegLooksPresent(String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        if (!path.contains("/") && !path.contains("\\")) {
            return true;
        }
        return Files.isRegularFile(Path.of(path));
    }

    private static String string(JsonObject object, String field) {
        JsonElement value = object.get(field);
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }

    private static boolean validSoundId(String id) {
        if (id == null || id.isEmpty() || id.length() > 32) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static String sanitizeName(String raw, String fallbackId) {
        String value = raw == null ? "" : raw.replaceAll("[\\p{Cntrl}]", "").trim();
        if (value.isEmpty()) {
            value = "Discord " + fallbackId;
        }
        if (value.length() > MAX_NAME) {
            value = value.substring(0, MAX_NAME);
        }
        return value;
    }
}
