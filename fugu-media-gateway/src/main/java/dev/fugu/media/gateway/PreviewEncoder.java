package dev.fugu.media.gateway;

import java.util.Locale;
import java.util.Optional;

/** Chooses a still PNG or a bounded animation for the preview endpoint. */
public final class PreviewEncoder {
    private PreviewEncoder() {}

    public static PreviewPng.Result encode(byte[] raw, boolean allowAnim) {
        if (raw == null || raw.length == 0) {
            return PreviewPng.Result.fail("EMPTY");
        }
        if (raw.length > InspectService.DEFAULT_MAX_BYTES) {
            return PreviewPng.Result.fail("OVERSIZED");
        }
        Optional<String> mime = InspectService.detectImageMime(raw);
        if (mime.isEmpty()) {
            return PreviewPng.Result.fail("PREVIEW_UNSUPPORTED");
        }
        try {
            return switch (mime.get()) {
                case "image/gif" -> GifPreview.encode(raw, allowAnim);
                case "image/webp" -> WebpPreview.encode(raw, allowAnim);
                default -> PreviewPng.encodeStill(raw);
            };
        } catch (RuntimeException ex) {
            return PreviewPng.Result.fail("BAD_IMAGE");
        }
    }

    public static boolean wantsAnimation(String accept) {
        if (accept == null || accept.isBlank()) {
            return false;
        }
        return accept.toLowerCase(Locale.ROOT).contains(AnimPng.CONTENT_TYPE);
    }
}
