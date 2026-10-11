package dev.fugu.media.bridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Pure selection of Discord attachments that may become click-to-load offers. */
public final class DiscordAttachmentFilter {
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final Set<String> MIME = Set.of("image/png", "image/jpeg", "image/gif", "image/webp");
    private static final Set<String> EXT = Set.of("png", "jpg", "jpeg", "gif", "webp");

    public record View(String url, String filename, String contentType, int size, boolean imageFlag) {}

    private DiscordAttachmentFilter() {}

    public static List<View> select(List<View> attachments, boolean webhook, String content, boolean linkedChannel) {
        if (!linkedChannel || attachments == null || attachments.isEmpty()) {
            return List.of();
        }
        if (webhook && content != null && content.contains("assetId=")) {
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
            out.add(view);
        }
        return List.copyOf(out);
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
