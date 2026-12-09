package dev.fugu.companion.fabric.jukebox;

import dev.fugu.jukebox.core.model.PlayerEqState;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java wire payload builders and tab parser shared by client UI/networking and headless unit
 * tests (so tests never require Minecraft client classes on the worker classpath).
 */
public final class JukeboxWireHelpers {
    private JukeboxWireHelpers() {}

    public static Map<String, Object> buildControlFields(
            String instanceId, String action, long positionMs) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (instanceId != null && !instanceId.isBlank()) {
            fields.put("instanceId", instanceId);
        }
        fields.put("action", action);
        if (positionMs >= 0L) {
            fields.put("positionMs", positionMs);
        }
        return fields;
    }

    public static Map<String, Object> buildSyncListenFields(String hostUuid) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("hostUuid", hostUuid == null ? "" : hostUuid.trim());
        return fields;
    }

    public static Map<String, Object> buildSyncAllowToggleFields(boolean allow) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("allow", allow);
        return fields;
    }

    public static Map<String, Object> buildGrabTrackFields(
            String sessionId, String trackId, boolean autoPlay) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (sessionId != null && !sessionId.isBlank()) {
            fields.put("sessionId", sessionId);
        }
        if (trackId != null && !trackId.isBlank()) {
            fields.put("trackId", trackId);
        }
        fields.put("autoPlay", autoPlay);
        return fields;
    }

    public static int parseTab(String tab) {
        if (tab == null) {
            return 0;
        }
        return switch (tab.trim().toLowerCase(Locale.ROOT)) {
            case "library" -> 0;
            case "album", "albums" -> 1;
            case "eq", "equalizer" -> 2;
            case "settings", "nearby", "sync" -> 3;
            case "discover", "search", "sub", "subs", "subscriptions" -> 4;
            default -> 0;
        };
    }

    public static Map<String, Object> buildEqUpdatePayload(
            PlayerEqState next, String action, Map<String, Object> extra) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action", action);
        payload.put("revision", next.revision());
        if (extra != null) {
            payload.putAll(extra);
        }
        return payload;
    }

    public static Map<String, Object> buildCatalogSearchFields(
            String requestId, String source, String query, int limit) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (requestId != null && !requestId.isBlank()) {
            fields.put("requestId", requestId);
        }
        fields.put("source", source == null || source.isBlank() ? "APPLE" : source);
        fields.put("query", query == null ? "" : query.trim());
        fields.put("limit", Math.max(1, Math.min(10, limit <= 0 ? 8 : limit)));
        return fields;
    }

    public static Map<String, Object> buildIngestSearchFields(
            String title, String artist, String coverUrl, String sourceKey, boolean autoPlay, String instanceId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("title", title == null ? "" : title.trim());
        if (artist != null && !artist.isBlank()) {
            fields.put("artist", artist.trim());
        }
        if (coverUrl != null && !coverUrl.isBlank()) {
            fields.put("coverUrl", coverUrl.trim());
        }
        if (sourceKey != null && !sourceKey.isBlank()) {
            fields.put("sourceKey", sourceKey.trim());
        }
        fields.put("autoPlay", autoPlay);
        if (instanceId != null && !instanceId.isBlank()) {
            fields.put("instanceId", instanceId);
        }
        return fields;
    }
}
