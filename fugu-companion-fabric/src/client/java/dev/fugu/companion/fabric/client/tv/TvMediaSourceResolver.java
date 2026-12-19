package dev.fugu.companion.fabric.client.tv;

import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvSharedMediaView;

/**
 * Rebuilds the canonical watch URL for a shared TV media view from its service
 * candidate and normalized id (B-280). Pure and allocation-light; returns null
 * for unsupported candidates or ids outside [A-Za-z0-9_-]{1,64}.
 */
public final class TvMediaSourceResolver {
    private static final int MAX_ID_LENGTH = 64;

    private TvMediaSourceResolver() {
    }

    public static String resolve(TvSharedMediaView media) {
        if (media == null) {
            return null;
        }
        return resolve(media.serviceCandidate(), media.normalizedId());
    }

    public static String resolve(TvMediaReference.ServiceCandidate candidate, String normalizedId) {
        if (candidate == null || !isValidId(normalizedId)) {
            return null;
        }
        return switch (candidate) {
            case YOUTUBE -> "https://www.youtube.com/watch?v=" + normalizedId;
            case NICO_NICO -> "https://www.nicovideo.jp/watch/" + normalizedId;
            case DIRECT_MEDIA, UNKNOWN -> null;
        };
    }

    static boolean isValidId(String normalizedId) {
        if (normalizedId == null || normalizedId.isEmpty() || normalizedId.length() > MAX_ID_LENGTH) {
            return false;
        }
        for (int i = 0; i < normalizedId.length(); i++) {
            char c = normalizedId.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }
}
