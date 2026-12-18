package dev.fugu.media.bridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * Pure selection of Discord voice attachments (B-261 inbound).
 * A voice attachment has an {@code audio/*} content type or an {@code .ogg}/{@code .opus} filename.
 * Self webhook posts (caption / recent URL matched in {@link SelfPostTracker}) are excluded,
 * mirroring {@link DiscordAttachmentFilter} for images.
 */
public final class VoiceAttachmentFilter {
    /** Gateway voice size cap (B-261 §4.1). Larger attachments are never imported. */
    public static final int MAX_BYTES = 512 * 1024;

    private VoiceAttachmentFilter() {}

    public static List<DiscordAttachmentFilter.View> select(
            List<DiscordAttachmentFilter.View> attachments,
            boolean webhook,
            String content,
            boolean linkedChannel,
            Predicate<String> isSelfPostedUrl,
            boolean recentSelfCaption) {
        if (!linkedChannel || attachments == null || attachments.isEmpty()) {
            return List.of();
        }
        if (webhook && DiscordAttachmentFilter.isSelfWebhookCaption(content, recentSelfCaption)) {
            return List.of();
        }
        List<DiscordAttachmentFilter.View> out = new ArrayList<>();
        for (DiscordAttachmentFilter.View view : attachments) {
            if (view == null || view.url() == null || view.url().isBlank()) {
                continue;
            }
            if (view.size() > MAX_BYTES) {
                continue;
            }
            if (DiscordCdnUrls.reject(view.url()).isPresent()) {
                continue;
            }
            if (!isVoice(view)) {
                continue;
            }
            if (isSelfPostedUrl != null) {
                String normalized = DiscordAttachmentFilter.normalizeUrl(view.url());
                if (isSelfPostedUrl.test(normalized) || isSelfPostedUrl.test(view.url())) {
                    continue;
                }
            }
            out.add(view);
        }
        return List.copyOf(out);
    }

    static boolean isVoice(DiscordAttachmentFilter.View view) {
        String mime = normalizeMime(view.contentType());
        if (mime != null && mime.startsWith("audio/")) {
            return true;
        }
        String ext = extension(view.filename());
        return "ogg".equals(ext) || "opus".equals(ext);
    }

    private static String normalizeMime(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return null;
        }
        String mime = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (mime.isEmpty() || "application/octet-stream".equals(mime)) {
            return null;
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
