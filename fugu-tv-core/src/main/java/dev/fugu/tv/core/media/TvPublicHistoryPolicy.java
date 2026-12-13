package dev.fugu.tv.core.media;

import java.util.Locale;

/** Policy gate for exposing a media reference in shared/public history surfaces. */
public final class TvPublicHistoryPolicy {
    private TvPublicHistoryPolicy() {
    }

    public static boolean isEligibleForPublicHistory(TvMediaReference reference) {
        return reference != null
                && reference.accessStatus() == TvMediaReference.AccessStatus.VERIFIED_PUBLIC
                && !reference.liveHint();
    }

    /** Auxiliary filter only; a content type alone never authorizes playback or sharing. */
    public static boolean isAllowedDirectMediaContentType(String contentType) {
        if (contentType == null) {
            return false;
        }
        String normalized = contentType.trim().toLowerCase(Locale.ROOT);
        int semi = normalized.indexOf(';');
        if (semi >= 0) {
            normalized = normalized.substring(0, semi).trim();
        }
        return normalized.equals("video/mp4") || normalized.equals("video/webm");
    }
}
