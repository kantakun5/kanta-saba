package dev.fugu.soundboard;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
        SoundboardRuntime initialRuntime = plugin.runtime();
        CustomSoundCatalog initialCatalog = initialRuntime == null ? null : initialRuntime.custom;
        SoundboardPackSettings packSettings = plugin.packSettings();
        CompletableFuture.runAsync(
                () -> {
                    try {
                        List<CustomSoundCatalog.Entry> imported = fetchAndConvert(settings, secret);
                        if (imported.isEmpty()) {
                            Bukkit.getScheduler()
                                    .runTask(
                                            plugin,
                                            () -> {
                                                try {
                                                    sender.sendMessage(
                                                            SoundboardMessages.failure(
                                                                    SoundboardTexts.importNoSounds()));
                                                } finally {
                                                    running.set(false);
                                                }
                                            });
                            return;
                        }
                        if (initialCatalog == null) {
                            throw new IllegalStateException("custom catalog unavailable");
                        }
                        // BUG-056: Save catalog & build resource pack ZIP off the main thread.
                        List<CustomSoundCatalog.Entry> next = new ArrayList<>();
                        for (CustomSoundCatalog.Entry entry : initialCatalog.entries()) {
                            if (!entry.id().startsWith("discord_")) {
                                next.add(entry);
                            }
                        }
                        next.addAll(imported);
                        initialCatalog.save(next);
                        CustomSoundCatalog refreshed =
                                CustomSoundCatalog.load(
                                        plugin.getDataFolder().toPath(), plugin.getLogger());
                        byte[] prebuiltPack =
                                (packSettings != null
                                                && packSettings.enabled()
                                                && !refreshed.isEmpty())
                                        ? ResourcePackBuilder.build(refreshed)
                                        : null;
                        int importedCount = imported.size();
                        Bukkit.getScheduler()
                                .runTask(
                                        plugin,
                                        () -> finish(sender, importedCount, refreshed, prebuiltPack));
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

    private void finish(
            CommandSender sender,
            int importedCount,
            CustomSoundCatalog refreshed,
            byte[] prebuiltPack) {
        try {
            if (!plugin.applyPrebuiltReload(refreshed, prebuiltPack)) {
                sender.sendMessage(SoundboardMessages.failure(SoundboardTexts.importFailed()));
                return;
            }
            sender.sendMessage(
                    SoundboardMessages.success(SoundboardTexts.importDone(importedCount)));
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .warning("Discord sound import apply failed: " + ex.getClass().getSimpleName());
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
            Path tempOgg = Files.createTempFile(folder, id + "-", ".ogg.tmp");
            try {
                download(client, CDN + soundId, temp);
                convert(settings.ffmpegPath(), temp, tempOgg);
                if (!Files.isRegularFile(tempOgg) || Files.size(tempOgg) <= 0L) {
                    continue;
                }
                // BUG-055: Atomically replace only after conversion succeeds; preserve prior valid Ogg on error.
                replaceAtomically(tempOgg, ogg);
            } catch (Exception ex) {
                plugin.getLogger()
                        .warning(
                                "Skipping Discord sound "
                                        + soundId
                                        + ": "
                                        + ex.getClass().getSimpleName()
                                        + detail(ex));
                continue;
            } finally {
                Files.deleteIfExists(temp);
                Files.deleteIfExists(tempOgg);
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
        HttpResponse<InputStream> response =
                client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = response.body()) {
            if (response.statusCode() != 200) {
                throw new IOException("Discord CDN status " + response.statusCode());
            }
            long contentLength = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
            if (contentLength > MAX_DOWNLOAD_BYTES) {
                throw new IOException("Discord sound is too large");
            }
            copyBounded(in, target, MAX_DOWNLOAD_BYTES);
        }
    }

    /** Streams at most {@code maxBytes} to {@code target}, aborting immediately on overflow (BUG-054). */
    static long copyBounded(InputStream in, Path target, long maxBytes) throws IOException {
        long total = 0L;
        byte[] buf = new byte[8192];
        try (OutputStream out =
                Files.newOutputStream(
                        target,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("Discord sound is too large");
                }
                out.write(buf, 0, n);
            }
        } catch (IOException ex) {
            Files.deleteIfExists(target);
            throw ex;
        }
        return total;
    }

    /** Atomically moves {@code tempFile} into {@code target}, preserving prior target on failure (BUG-055). */
    static void replaceAtomically(Path tempFile, Path target) throws IOException {
        try {
            Files.move(
                    tempFile,
                    target,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(tempFile, target, StandardCopyOption.REPLACE_EXISTING);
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
