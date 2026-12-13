package dev.fugu.tv.core.protocol;

import dev.fugu.tv.core.media.TvMediaReference;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Shared (broadcast-safe) view of the currently playing media. By construction it
 * carries no URL credentials, cookies, OAuth material, signed URLs or per-user
 * shelf data; {@link TvPayloadSafetyGuard} is the second layer on top of that.
 */
public record TvSharedMediaView(
        String normalizedId,
        TvMediaReference.ServiceCandidate serviceCandidate,
        String title,
        long durationSec,
        String thumbnailUrlOrEmpty,
        TvMediaReference.AccessStatus accessStatus,
        TvMediaReference.Seekability seekability) {

    public TvSharedMediaView {
        Objects.requireNonNull(normalizedId, "normalizedId");
        Objects.requireNonNull(serviceCandidate, "serviceCandidate");
        title = title == null ? "" : title;
        if (durationSec < 0) {
            throw new IllegalArgumentException("durationSec must not be negative");
        }
        thumbnailUrlOrEmpty = thumbnailUrlOrEmpty == null ? "" : thumbnailUrlOrEmpty;
        Objects.requireNonNull(accessStatus, "accessStatus");
        Objects.requireNonNull(seekability, "seekability");
    }

    public static TvSharedMediaView fromReference(TvMediaReference reference, String title,
            long durationSec, String thumbnailUrlOrEmpty) {
        Objects.requireNonNull(reference, "reference");
        return new TvSharedMediaView(reference.normalizedId(), reference.serviceCandidate(), title,
                durationSec, thumbnailUrlOrEmpty, reference.accessStatus(), reference.seekability());
    }

    public boolean isLiveHint() {
        return seekability == TvMediaReference.Seekability.NON_SEEKABLE_LIVE;
    }

    Map<String, Object> toJsonMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("normalizedId", normalizedId);
        map.put("serviceCandidate", serviceCandidate.name());
        map.put("title", title);
        map.put("durationSec", durationSec);
        map.put("thumbnailUrlOrEmpty", thumbnailUrlOrEmpty);
        map.put("accessStatus", accessStatus.name());
        map.put("seekability", seekability.name());
        return map;
    }

    @SuppressWarnings("unchecked")
    static TvSharedMediaView fromJsonMap(Map<String, Object> map) {
        TvStrictJson.requireExactKeys(map, "normalizedId", "serviceCandidate", "title", "durationSec",
                "thumbnailUrlOrEmpty", "accessStatus", "seekability");
        return new TvSharedMediaView(
                TvStrictJson.requireString(map, "normalizedId"),
                parseEnum(TvMediaReference.ServiceCandidate.class,
                        TvStrictJson.requireString(map, "serviceCandidate"), "serviceCandidate"),
                TvStrictJson.requireString(map, "title"),
                TvStrictJson.requireLong(map, "durationSec"),
                TvStrictJson.requireString(map, "thumbnailUrlOrEmpty"),
                parseEnum(TvMediaReference.AccessStatus.class,
                        TvStrictJson.requireString(map, "accessStatus"), "accessStatus"),
                parseEnum(TvMediaReference.Seekability.class,
                        TvStrictJson.requireString(map, "seekability"), "seekability"));
    }

    static <E extends Enum<E>> E parseEnum(Class<E> type, String raw, String field) {
        try {
            return Enum.valueOf(type, raw);
        } catch (Exception e) {
            throw new IllegalArgumentException("Unknown value for " + field + ": " + raw, e);
        }
    }

    Map<String, Object> toMap() {
        return toJsonMap();
    }
}
