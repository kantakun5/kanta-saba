package dev.fugu.media.gateway;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

/** Posts inspected assets to Discord via webhook — bytes stay in the gateway process. */
public final class DiscordWebhookPoster {
    /** Discord voice-message attachment filename (B-261). */
    public static final String VOICE_FILENAME = "voice-message.ogg";
    /** Discord {@code flags} bit for voice messages: {@code 1 << 13} = 8192. */
    public static final int VOICE_MESSAGE_FLAG = 8192;

    public record Result(
            boolean ok, String code, String messageUrl, String attachmentUrl, String detail, boolean voiceMessage) {
        /** Previous 5-component shape (never a voice message). */
        public Result(boolean ok, String code, String messageUrl, String attachmentUrl, String detail) {
            this(ok, code, messageUrl, attachmentUrl, detail, false);
        }

        static Result fail(String code, String detail) {
            return new Result(false, code, null, null, detail, false);
        }

        static Result ok(String messageUrl, String attachmentUrl, String detail) {
            return new Result(true, "OK", messageUrl, attachmentUrl, detail, false);
        }

        static Result ok(String messageUrl, String attachmentUrl, String detail, boolean voiceMessage) {
            return new Result(true, "OK", messageUrl, attachmentUrl, detail, voiceMessage);
        }
    }

    private final String webhookUrl;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;

    public DiscordWebhookPoster(String webhookUrl) {
        this(webhookUrl, 3000, 15000);
    }

    public DiscordWebhookPoster(String webhookUrl, int connectTimeoutMs, int readTimeoutMs) {
        this.webhookUrl = webhookUrl;
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
    }

    public boolean enabled() {
        return webhookUrl != null && !webhookUrl.isBlank();
    }

    public Result post(byte[] body, String filename, String contentType, String caption) throws IOException {
        if (!enabled()) {
            return Result.fail("DISCORD_DISABLED", "webhook url not configured");
        }
        if (body == null || body.length == 0) {
            return Result.fail("EMPTY", "no bytes");
        }
        String boundary = "----FuguMedia" + UUID.randomUUID().toString().replace("-", "");
        byte[] multipart = buildMultipart(boundary, body, filename, contentType, caption);
        return sendMultipart(boundary, multipart);
    }

    /**
     * Posts a voice asset as a Discord voice message (flags/waveform/duration). When Discord
     * rejects that form with an HTTP error, retries exactly once as a plain audio attachment
     * and reports {@code voiceMessage=false} on that fallback success. The webhook URL itself
     * is never included in results or logs.
     */
    public Result postVoice(byte[] body, String caption, long durationMs, String waveformBase64)
            throws IOException {
        if (!enabled()) {
            return Result.fail("DISCORD_DISABLED", "webhook url not configured");
        }
        if (body == null || body.length == 0) {
            return Result.fail("EMPTY", "no bytes");
        }
        String boundary = "----FuguMedia" + UUID.randomUUID().toString().replace("-", "");
        byte[] multipart = buildVoiceMultipart(boundary, body, caption, durationMs, waveformBase64);
        Result attempted = sendMultipart(boundary, multipart);
        if (attempted.ok()) {
            return Result.ok(attempted.messageUrl(), attempted.attachmentUrl(), attempted.detail(), true);
        }
        if (!attempted.code().startsWith("DISCORD_HTTP_")) {
            return attempted;
        }
        Result fallback = post(body, VOICE_FILENAME, InspectService.VOICE_MIME, caption);
        if (fallback.ok()) {
            return Result.ok(fallback.messageUrl(), fallback.attachmentUrl(), fallback.detail(), false);
        }
        return fallback;
    }

    private Result sendMultipart(String boundary, byte[] multipart) throws IOException {
        String postUrl = webhookUrl.contains("?") ? webhookUrl + "&wait=true" : webhookUrl + "?wait=true";
        HttpURLConnection conn = (HttpURLConnection) URI.create(postUrl).toURL().openConnection();
        conn.setConnectTimeout(connectTimeoutMs);
        conn.setReadTimeout(readTimeoutMs);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
        conn.setFixedLengthStreamingMode(multipart.length);
        try (OutputStream out = conn.getOutputStream()) {
            out.write(multipart);
        }
        int code = conn.getResponseCode();
        InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String json = stream == null ? "" : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        conn.disconnect();
        if (code < 200 || code >= 300) {
            return Result.fail("DISCORD_HTTP_" + code, truncate(json, 200));
        }
        String messageUrl = extractUrlish(json, "\"url\":\"");
        // Prefer attachment CDN url if present
        String attachmentUrl = extractAfter(json, "\"attachments\"");
        if (attachmentUrl != null) {
            attachmentUrl = extractUrlish(attachmentUrl, "\"url\":\"");
        }
        return Result.ok(messageUrl, attachmentUrl, "posted");
    }

    static byte[] buildMultipart(
            String boundary, byte[] file, String filename, String contentType, String caption)
            throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        String payloadJson =
                "{\"content\":"
                        + jsonString(caption == null || caption.isBlank() ? "Fugu media upload" : caption)
                        + "}";
        writePart(bos, boundary, "payload_json", null, "application/json", payloadJson.getBytes(StandardCharsets.UTF_8));
        writePart(
                bos,
                boundary,
                "files[0]",
                filename,
                contentType == null ? "application/octet-stream" : contentType,
                file);
        bos.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return bos.toByteArray();
    }

    static byte[] buildVoiceMultipart(
            String boundary, byte[] file, String caption, long durationMs, String waveformBase64)
            throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        String waveform =
                (waveformBase64 == null || waveformBase64.isBlank())
                        ? VoiceOggParser.ZERO_WAVEFORM_BASE64
                        : waveformBase64;
        String payloadJson =
                "{\"content\":"
                        + jsonString(caption == null || caption.isBlank() ? "Fugu media upload" : caption)
                        + ",\"flags\":"
                        + VOICE_MESSAGE_FLAG
                        + ",\"attachments\":[{\"id\":0,\"filename\":\""
                        + VOICE_FILENAME
                        + "\",\"duration_sec\":"
                        + formatDurationSec(durationMs)
                        + ",\"waveform\":"
                        + jsonString(waveform)
                        + "}]}";
        writePart(bos, boundary, "payload_json", null, "application/json", payloadJson.getBytes(StandardCharsets.UTF_8));
        writePart(bos, boundary, "files[0]", VOICE_FILENAME, InspectService.VOICE_MIME, file);
        bos.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return bos.toByteArray();
    }

    /** Formats milliseconds as a JSON float number of seconds (never locale-dependent). */
    static String formatDurationSec(long durationMs) {
        long ms = Math.max(0L, durationMs);
        long seconds = ms / 1000L;
        long remainder = ms % 1000L;
        if (remainder == 0L) {
            return seconds + ".0";
        }
        String frac = String.format(java.util.Locale.ROOT, "%03d", remainder);
        int end = frac.length();
        while (end > 0 && frac.charAt(end - 1) == '0') {
            end--;
        }
        return seconds + "." + frac.substring(0, end);
    }

    private static void writePart(
            ByteArrayOutputStream bos,
            String boundary,
            String name,
            String filename,
            String contentType,
            byte[] data)
            throws IOException {
        bos.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        if (filename == null) {
            bos.write(
                    ("Content-Disposition: form-data; name=\"" + name + "\"\r\n")
                            .getBytes(StandardCharsets.UTF_8));
        } else {
            bos.write(
                    ("Content-Disposition: form-data; name=\""
                                    + name
                                    + "\"; filename=\""
                                    + filename
                                    + "\"\r\n")
                            .getBytes(StandardCharsets.UTF_8));
        }
        bos.write(("Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        bos.write(data);
        bos.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    private static String jsonString(String s) {
        if (s == null) {
            return "\"\"";
        }
        StringBuilder out = new StringBuilder(s.length() + 2);
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
        return out.toString();
    }

    private static String extractUrlish(String json, String needle) {
        if (json == null) {
            return null;
        }
        int i = json.indexOf(needle);
        if (i < 0) {
            return null;
        }
        int start = i + needle.length();
        int end = json.indexOf('"', start);
        return end < 0 ? null : json.substring(start, end);
    }

    private static String extractAfter(String json, String marker) {
        int i = json.indexOf(marker);
        return i < 0 ? null : json.substring(i);
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** Test helper: parse attachment url from Discord-like JSON. */
    static Optional<String> parseAttachmentUrl(String json) {
        String section = extractAfter(json, "\"attachments\"");
        if (section == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(extractUrlish(section, "\"url\":\""));
    }
}
