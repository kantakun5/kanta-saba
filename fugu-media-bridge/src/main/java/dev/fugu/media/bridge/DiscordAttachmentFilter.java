package dev.fugu.media.bridge;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Pure selection of Discord attachments that may become click-to-load offers. */
public final class DiscordAttachmentFilter {
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final Set<String> MIME = Set.of("image/png", "image/jpeg", "image/gif", "image/webp");
    private static final Set<String> EXT = Set.of("png", "jpg", "jpeg", "gif", "webp");
    private static final Pattern SELF_CAPTION_PATTERN = Pattern.compile("^MC:[A-Za-z0-9_]{1,16}$");

    public record View(String url, String filename, String contentType, int size, boolean imageFlag) {}

    private DiscordAttachmentFilter() {}

    public static List<View> select(List<View> attachments, boolean webhook, String content, boolean linkedChannel) {
        return select(attachments, webhook, content, linkedChannel, null, false);
    }

    public static List<View> select(
            List<View> attachments,
            boolean webhook,
            String content,
            boolean linkedChannel,
            Predicate<String> isSelfPostedUrl,
            boolean recentSelfCaption) {
        if (!linkedChannel || attachments == null || attachments.isEmpty()) {
            return List.of();
        }
        if (webhook && isSelfWebhookCaption(content, recentSelfCaption)) {
            return List.of();
        }
        List<View> out = new ArrayList<>();
        for (View view : attachments) {
            if (view == null || view.url() == null) {
                continue;
            }
            if (view.size() > MAX_BYTES) {
                continue;
            }
            if (DiscordCdnUrls.reject(view.url()).isPresent()) {
                continue;
            }
            if (!typeOk(view)) {
                continue;
            }
            if (isSelfPostedUrl != null) {
                String normalized = normalizeUrl(view.url());
                if (isSelfPostedUrl.test(normalized) || isSelfPostedUrl.test(view.url())) {
                    continue;
                }
            }
            out.add(view);
        }
        return List.copyOf(out);
    }

    static boolean isSelfWebhookCaption(String content, boolean recentSelfCaption) {
        if (recentSelfCaption) {
            return true;
        }
        if (content == null) {
            return false;
        }
        if (content.contains("assetId=")) {
            return true;
        }
        return SELF_CAPTION_PATTERN.matcher(content.trim()).matches();
    }

    static String normalizeUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim();
        try {
            URI uri = new URI(trimmed);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            if (!scheme.isEmpty() && !host.isEmpty()) {
                int port = uri.getPort();
                String portPart = (port != -1 && port != 443) ? ":" + port : "";
                return scheme + "://" + host + portPart + path;
            }
        } catch (URISyntaxException ignored) {
            // fall back to simple query/fragment strip
        }
        int q = trimmed.indexOf('?');
        int h = trimmed.indexOf('#');
        int cut = (q >= 0 && h >= 0) ? Math.min(q, h) : Math.max(q, h);
        return cut >= 0 ? trimmed.substring(0, cut) : trimmed;
    }

    static boolean typeOk(View view) {
        String mime = normalizeMime(view.contentType());
        String ext = extension(view.filename());
        if (mime != null && !MIME.contains(mime)) {
            return false;
        }
        if (ext != null && !EXT.contains(ext)) {
            return false;
        }
        if (mime == null && ext == null && !view.imageFlag()) {
            return false;
        }
        return true;
    }

    private static String normalizeMime(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return null;
        }
        String mime = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (mime.isEmpty() || "application/octet-stream".equals(mime)) {
            return null;
        }
        if ("image/jpg".equals(mime)) {
            return "image/jpeg";
        }
        return mime;
    }

    private static String extension(String filename) {
        if (filename == null || filename.isBlank()) {
            return null;
        }
        String name = filename.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return null;
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
