package dev.fugu.jukebox.net;

import dev.fugu.jukebox.core.model.EqBand;
import dev.fugu.jukebox.core.model.EqProfile;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import dev.fugu.jukebox.core.protocol.StrictJson;
import dev.fugu.jukebox.core.security.JukeboxToken;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pure C2S frame validator, per-player per-op rate limiter, typed arg validator for all 15 ops,
 * and object-level authorization router (JB-13 / JB-30 / JB-32).
 */
public final class ProtocolAuthRouter {
    public static final Set<String> VALID_C2S_OPS = Set.of(
            "HELLO",
            "INTERACT_JUKEBOX",
            "KEY_ACTION",
            "INGEST_URL",
            "PLAY_TRACK",
            "PLAY_ALBUM",
            "CONTROL",
            "ALBUM_MUTATE",
            "EQ_UPDATE",
            "VOLUME_UPDATE",
            "HEADBANG_TOGGLE",
            "COVER_REFETCH",
            "GRAB_TRACK",
            "REQUEST_LIBRARY",
            "REQUEST_COVER_TOKEN",
            "SYNC_LISTEN",
            "SYNC_STOP",
            "SYNC_ALLOW_TOGGLE",
            JukeboxProtocol.OP_CATALOG_SEARCH,
            JukeboxProtocol.OP_INGEST_SEARCH
    );

    private static final Set<String> VALID_KEY_ACTIONS = Set.of(
            "PLAY_PAUSE", "NEXT", "PREV", "VOL_UP", "VOL_DOWN"
    );

    private static final Set<String> VALID_CONTROL_ACTIONS = Set.of(
            "PAUSE", "RESUME", "PLAY_PAUSE", "STOP", "NEXT", "PREV", "SEEK", "TOGGLE_BACKPACK"
    );

    public enum RejectCode {
        NONE,
        OVERSIZE_FRAME,
        DECODE_ERROR,
        UNKNOWN_OP,
        RATE_LIMITED,
        UNAUTHORIZED,
        INVALID_ARGS
    }

    public record RouteResult(boolean accepted, RejectCode rejectCode, String detail) {
        public static RouteResult ok() {
            return new RouteResult(true, RejectCode.NONE, "");
        }

        public static RouteResult reject(RejectCode code, String detail) {
            return new RouteResult(false, code, detail == null ? "" : detail);
        }
    }

    /**
     * Object-level authorization oracle injected by the server (or mocked in unit tests).
     */
    public interface AuthOracle {
        boolean canControlInstance(UUID actorUuid, boolean isAdmin, UUID instanceId);

        boolean canInteractBlock(UUID actorUuid, boolean isAdmin, String action, String worldName, int x, int y, int z);

        boolean canViewCoverHash(UUID actorUuid, String coverHash);

        boolean canGrabTrack(UUID actorUuid, boolean isAdmin, String sessionId, UUID targetOwnerUuid);
    }

    /**
     * Dispatches validated and authorized C2S envelopes.
     */
    @FunctionalInterface
    public interface EnvelopeDispatcher {
        void dispatch(UUID actorUuid, boolean isAdmin, JukeboxProtocol.Envelope envelope);
    }

    private record RateRule(int maxRequests, long windowMs) {
    }

    private static final Map<String, RateRule> OP_RATE_RULES = Map.ofEntries(
            Map.entry("HELLO", new RateRule(5, 10_000L)),
            Map.entry("INTERACT_JUKEBOX", new RateRule(10, 5_000L)),
            Map.entry("KEY_ACTION", new RateRule(25, 5_000L)),
            Map.entry("INGEST_URL", new RateRule(5, 60_000L)),
            Map.entry("PLAY_TRACK", new RateRule(15, 5_000L)),
            Map.entry("PLAY_ALBUM", new RateRule(15, 5_000L)),
            Map.entry("CONTROL", new RateRule(25, 5_000L)),
            Map.entry("ALBUM_MUTATE", new RateRule(20, 10_000L)),
            Map.entry("EQ_UPDATE", new RateRule(60, 5_000L)),
            Map.entry("VOLUME_UPDATE", new RateRule(40, 5_000L)),
            Map.entry("HEADBANG_TOGGLE", new RateRule(10, 5_000L)),
            Map.entry("COVER_REFETCH", new RateRule(5, 30_000L)),
            Map.entry("GRAB_TRACK", new RateRule(10, 10_000L)),
            Map.entry("REQUEST_LIBRARY", new RateRule(15, 5_000L)),
            Map.entry("REQUEST_COVER_TOKEN", new RateRule(40, 5_000L)),
            Map.entry("SYNC_LISTEN", new RateRule(15, 5_000L)),
            Map.entry("SYNC_STOP", new RateRule(15, 5_000L)),
            Map.entry("SYNC_ALLOW_TOGGLE", new RateRule(10, 5_000L)),
            Map.entry(JukeboxProtocol.OP_CATALOG_SEARCH, new RateRule(10, 60_000L)),
            Map.entry(JukeboxProtocol.OP_INGEST_SEARCH, new RateRule(5, 60_000L))
    );

    private final AuthOracle authOracle;
    private final EnvelopeDispatcher dispatcher;
    private final Map<String, Deque<Long>> rateBuckets = new HashMap<>();

    public ProtocolAuthRouter(AuthOracle authOracle, EnvelopeDispatcher dispatcher) {
        this.authOracle = Objects.requireNonNull(authOracle, "authOracle");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
    }

    public RouteResult route(UUID actorUuid, boolean isAdmin, byte[] rawBytes, long nowMs) {
        if (actorUuid == null) {
            return RouteResult.reject(RejectCode.UNAUTHORIZED, "missing_actor");
        }
        if (rawBytes == null || rawBytes.length == 0) {
            return RouteResult.reject(RejectCode.DECODE_ERROR, "empty_frame");
        }
        if (rawBytes.length > JukeboxProtocol.MAX_FRAME_BYTES) {
            return RouteResult.reject(RejectCode.OVERSIZE_FRAME, "frame_exceeds_28672");
        }
        JukeboxProtocol.Envelope env;
        try {
            env = JukeboxProtocol.decodeEnvelope(rawBytes);
        } catch (IllegalArgumentException e) {
            return RouteResult.reject(RejectCode.DECODE_ERROR, e.getMessage());
        }
        String op = env.op();
        if (!VALID_C2S_OPS.contains(op)) {
            return RouteResult.reject(RejectCode.UNKNOWN_OP, op);
        }
        if (!allowRate(actorUuid, op, nowMs)) {
            return RouteResult.reject(RejectCode.RATE_LIMITED, op);
        }
        RouteResult authCheck = checkObjectAuthAndArgs(actorUuid, isAdmin, env);
        if (!authCheck.accepted()) {
            return authCheck;
        }
        try {
            dispatcher.dispatch(actorUuid, isAdmin, env);
        } catch (IllegalArgumentException e) {
            return RouteResult.reject(RejectCode.INVALID_ARGS, e.getMessage());
        }
        return RouteResult.ok();
    }

    public synchronized void clearPlayer(UUID actorUuid) {
        if (actorUuid == null) return;
        long nowMs = System.currentTimeMillis();
        String prefix = actorUuid + ":";
        rateBuckets.entrySet().removeIf(entry -> {
            String k = entry.getKey();
            if (!k.startsWith(prefix)) {
                return false;
            }
            String op = k.substring(prefix.length());
            if (JukeboxProtocol.OP_CATALOG_SEARCH.equals(op)
                    || JukeboxProtocol.OP_INGEST_SEARCH.equals(op)
                    || "INGEST_URL".equals(op)) {
                RateRule rule = OP_RATE_RULES.getOrDefault(op, new RateRule(15, 60_000L));
                long cutoff = nowMs - rule.windowMs();
                Deque<Long> dq = entry.getValue();
                while (!dq.isEmpty() && dq.peekFirst() <= cutoff) {
                    dq.removeFirst();
                }
                return dq.isEmpty();
            }
            return true;
        });
    }

    private synchronized boolean allowRate(UUID actorUuid, String op, long nowMs) {
        RateRule rule = OP_RATE_RULES.getOrDefault(op, new RateRule(15, 5_000L));
        String key = actorUuid + ":" + op;
        Deque<Long> q = rateBuckets.computeIfAbsent(key, k -> new ArrayDeque<>());
        long cutoff = nowMs - rule.windowMs();
        while (!q.isEmpty() && q.peekFirst() <= cutoff) {
            q.removeFirst();
        }
        if (q.size() >= rule.maxRequests()) {
            return false;
        }
        q.addLast(nowMs);
        return true;
    }

    private RouteResult checkObjectAuthAndArgs(UUID actorUuid, boolean isAdmin, JukeboxProtocol.Envelope env) {
        Map<String, Object> p = env.payload();
        try {
            return switch (env.op()) {
                case "HELLO" -> validateHello(p);
                case "INTERACT_JUKEBOX" -> validateInteractJukebox(actorUuid, isAdmin, p);
                case "KEY_ACTION" -> validateKeyAction(p);
                case "INGEST_URL" -> validateIngestUrl(actorUuid, isAdmin, p);
                case "PLAY_TRACK" -> validatePlayTrack(actorUuid, isAdmin, p);
                case "PLAY_ALBUM" -> validatePlayAlbum(actorUuid, isAdmin, p);
                case "CONTROL" -> validateControl(actorUuid, isAdmin, p);
                case "ALBUM_MUTATE" -> validateAlbumMutate(p);
                case "EQ_UPDATE" -> validateEqUpdate(p);
                case "VOLUME_UPDATE" -> validateVolumeUpdate(p);
                case "HEADBANG_TOGGLE" -> validateHeadbangToggle(p);
                case "COVER_REFETCH" -> validateCoverRefetch(p);
                case "GRAB_TRACK" -> validateGrabTrack(actorUuid, isAdmin, p);
                case "REQUEST_LIBRARY" -> validateRequestLibrary(p);
                case "REQUEST_COVER_TOKEN" -> validateRequestCoverToken(actorUuid, p);
                case "SYNC_LISTEN" -> validateSyncListen(p);
                case "SYNC_STOP" -> RouteResult.ok();
                case "SYNC_ALLOW_TOGGLE" -> validateSyncAllowToggle(p);
                case JukeboxProtocol.OP_CATALOG_SEARCH -> validateCatalogSearch(p);
                case JukeboxProtocol.OP_INGEST_SEARCH -> validateIngestSearch(actorUuid, isAdmin, p);
                default -> RouteResult.reject(RejectCode.UNKNOWN_OP, env.op());
            };
        } catch (IllegalArgumentException e) {
            return RouteResult.reject(RejectCode.INVALID_ARGS, e.getMessage());
        }
    }

    private RouteResult validateHello(Map<String, Object> p) {
        if (p.containsKey("clientVersion") && p.get("clientVersion") != null) {
            String v = StrictJson.requireString(p, "clientVersion");
            if (v.length() > 64) {
                return RouteResult.reject(RejectCode.INVALID_ARGS, "bad_client_version");
            }
        }
        if (p.containsKey("capabilities") && p.get("capabilities") != null) {
            List<Object> caps = StrictJson.requireArray(p, "capabilities");
            for (Object item : caps) {
                if (!(item instanceof String s) || s.length() > 64) {
                    return RouteResult.reject(RejectCode.INVALID_ARGS, "bad_capability");
                }
            }
        }
        return RouteResult.ok();
    }

    private RouteResult validateInteractJukebox(UUID actorUuid, boolean isAdmin, Map<String, Object> p) {
        String action = StrictJson.requireString(p, "action");
        if (!"OPEN_UI".equals(action) && !"TOGGLE_BACKPACK".equals(action)) {
            return RouteResult.reject(RejectCode.INVALID_ARGS, "bad_interact_action");
        }
        String world = requireNonBlankString(p, "world", 128);
        int x = StrictJson.requireInt(p, "x");
        int y = StrictJson.requireInt(p, "y");
        int z = StrictJson.requireInt(p, "z");
        if (!authOracle.canInteractBlock(actorUuid, isAdmin, action, world, x, y, z)) {
            return RouteResult.reject(RejectCode.UNAUTHORIZED, "block_interact_denied");
        }
        return RouteResult.ok();
    }

    private RouteResult validateKeyAction(Map<String, Object> p) {
        String action = requireNonBlankString(p, "action", 32).toUpperCase(Locale.ROOT);
        if (!VALID_KEY_ACTIONS.contains(action)) {
            return RouteResult.reject(RejectCode.INVALID_ARGS, "bad_key_action");
        }
        return RouteResult.ok();
    }

    private RouteResult validateIngestUrl(UUID actorUuid, boolean isAdmin, Map<String, Object> p) {
        String url = StrictJson.requireString(p, "url");
        if (url.isBlank() || url.length() > 2048) {
            return RouteResult.reject(RejectCode.INVALID_ARGS, "bad_url_length");
        }
        if (p.containsKey("playlist") && p.get("playlist") != null) {
            StrictJson.requireBoolean(p, "playlist");
        }
        if (p.containsKey("autoPlay") && p.get("autoPlay") != null) {
            StrictJson.requireBoolean(p, "autoPlay");
        }
        return checkOptionalInstanceAuth(actorUuid, isAdmin, p);
    }

    private RouteResult validateCatalogSearch(Map<String, Object> p) {
        requireNonBlankString(p, "query", 100);
        String src = validateOptionalString(p, "source", 24);
        if (!src.isBlank()) {
            String upper = src.toUpperCase(Locale.ROOT);
            if (!"APPLE".equals(upper) && !"YOUTUBE".equals(upper)) {
                return RouteResult.reject(RejectCode.INVALID_ARGS, "bad_search_source");
            }
        }
        validateOptionalString(p, "requestId", 64);
        if (p.containsKey("limit") && p.get("limit") != null) {
            int lim = StrictJson.requireInt(p, "limit");
            if (lim < 1 || lim > 20) {
                return RouteResult.reject(RejectCode.INVALID_ARGS, "bad_search_limit");
            }
        }
        return RouteResult.ok();
    }

    private RouteResult validateIngestSearch(UUID actorUuid, boolean isAdmin, Map<String, Object> p) {
        requireNonBlankString(p, "title", 200);
        validateOptionalString(p, "artist", 200);
        validateOptionalString(p, "coverUrl", 1024);
        validateOptionalString(p, "sourceKey", 128);
        if (p.containsKey("autoPlay") && p.get("autoPlay") != null) {
            StrictJson.requireBoolean(p, "autoPlay");
        }
        return checkOptionalInstanceAuth(actorUuid, isAdmin, p);
    }

    private RouteResult validatePlayTrack(UUID actorUuid, boolean isAdmin, Map<String, Object> p) {
        requireNonBlankString(p, "trackId", 128);
        return checkOptionalInstanceAuth(actorUuid, isAdmin, p);
    }

    private RouteResult validatePlayAlbum(UUID actorUuid, boolean isAdmin, Map<String, Object> p) {
        requireNonBlankString(p, "albumId", 128);
        if (p.containsKey("startIndex") && p.get("startIndex") != null) {
            int idx = StrictJson.requireInt(p, "startIndex");
            if (idx < 0) {
                return RouteResult.reject(RejectCode.INVALID_ARGS, "negative_start_index");
            }
        }
        return checkOptionalInstanceAuth(actorUuid, isAdmin, p);
    }

    private RouteResult validateControl(UUID actorUuid, boolean isAdmin, Map<String, Object> p) {
        String action = requireNonBlankString(p, "action", 32).toUpperCase(Locale.ROOT);
        if (!VALID_CONTROL_ACTIONS.contains(action)) {
            return RouteResult.reject(RejectCode.INVALID_ARGS, "bad_control_action");
        }
        boolean hasPos = p.containsKey("positionMs") && p.get("positionMs") != null;
        boolean hasSeek = p.containsKey("seekMs") && p.get("seekMs") != null;
        long resolvedPos = -1L;
        if (hasPos) {
            long pos = StrictJson.requireLong(p, "positionMs");
            if (pos < 0L) {
                return RouteResult.reject(RejectCode.INVALID_ARGS, "negative_position_ms");
            }
            resolvedPos = pos;
        }
        if (hasSeek) {
            long seek = StrictJson.requireLong(p, "seekMs");
            if (seek < -1L) {
                return RouteResult.reject(RejectCode.INVALID_ARGS, "invalid_seek_ms");
            }
            if (!hasPos) {
                resolvedPos = seek;
            }
        }
        if ("SEEK".equals(action) && resolvedPos < 0L) {
            return RouteResult.reject(RejectCode.INVALID_ARGS, "missing_seek_position");
        }
        return checkOptionalInstanceAuth(actorUuid, isAdmin, p);
    }

    private RouteResult validateAlbumMutate(Map<String, Object> p) {
        String action = requireNonBlankString(p, "action", 32).toUpperCase(Locale.ROOT);
        return switch (action) {
            case "CREATE" -> {
                requireNonBlankString(p, "name", 128);
                validateOptionalString(p, "trackId", 128);
                yield RouteResult.ok();
            }
            case "RENAME" -> {
                requireNonBlankString(p, "albumId", 128);
                requireNonBlankString(p, "name", 128);
                yield RouteResult.ok();
            }
            case "DELETE" -> {
                requireNonBlankString(p, "albumId", 128);
                yield RouteResult.ok();
            }
            case "ADD_TRACK" -> {
                requireNonBlankString(p, "albumId", 128);
                requireNonBlankString(p, "trackId", 128);
                yield RouteResult.ok();
            }
            case "REMOVE_TRACK" -> {
                requireNonBlankString(p, "albumId", 128);
                requireNonBlankString(p, "trackId", 128);
                if (p.containsKey("index") && p.get("index") != null) {
                    int idx = StrictJson.requireInt(p, "index");
                    if (idx < 0) {
                        yield RouteResult.reject(RejectCode.INVALID_ARGS, "negative_index");
                    }
                }
                yield RouteResult.ok();
            }
            case "REORDER" -> {
                requireNonBlankString(p, "albumId", 128);
                int from = StrictJson.requireInt(p, "fromIndex");
                int to = StrictJson.requireInt(p, "toIndex");
                if (from < 0 || to < 0) {
                    yield RouteResult.reject(RejectCode.INVALID_ARGS, "negative_reorder_index");
                }
                yield RouteResult.ok();
            }
            default -> RouteResult.reject(RejectCode.INVALID_ARGS, "bad_album_action");
        };
    }

    private RouteResult validateEqUpdate(Map<String, Object> p) {
        String action = requireNonBlankString(p, "action", 32).toUpperCase(Locale.ROOT);
        return switch (action) {
            case "SELECT_OWN", "SELECT_OTHERS", "DELETE_PROFILE", "DELETE" -> {
                requireNonBlankString(p, "profileId", 64);
                yield RouteResult.ok();
            }
            case "CREATE_PROFILE", "CREATE_CUSTOM" -> {
                requireNonBlankString(p, "name", 64);
                validateOptionalString(p, "baseProfileId", 64);
                validateOptionalString(p, "sourceId", 64);
                validateOptionalString(p, "profileId", 64);
                yield RouteResult.ok();
            }
            case "DUPLICATE_PROFILE", "DUPLICATE" -> {
                String src = validateOptionalString(p, "sourceId", 64);
                String base = validateOptionalString(p, "baseProfileId", 64);
                String pid = validateOptionalString(p, "profileId", 64);
                if (src.isBlank() && base.isBlank() && pid.isBlank()) {
                    yield RouteResult.reject(RejectCode.INVALID_ARGS, "missing_source_profile");
                }
                yield RouteResult.ok();
            }
            case "RENAME_PROFILE", "RENAME" -> {
                requireNonBlankString(p, "profileId", 64);
                requireNonBlankString(p, "name", 64);
                yield RouteResult.ok();
            }
            case "EDIT_OWN_BAND", "EDIT_OTHERS_BAND" -> {
                int idx = StrictJson.requireInt(p, "bandIndex");
                if (idx < 0 || idx >= EqProfile.BAND_COUNT) {
                    yield RouteResult.reject(RejectCode.INVALID_ARGS, "bad_band_index");
                }
                if (p.containsKey("gainDb") && p.get("gainDb") != null) {
                    double g = StrictJson.requireDouble(p, "gainDb");
                    if (!Double.isFinite(g)) {
                        yield RouteResult.reject(RejectCode.INVALID_ARGS, "non_finite_gain");
                    }
                }
                if (p.containsKey("q") && p.get("q") != null) {
                    double q = StrictJson.requireDouble(p, "q");
                    if (!Double.isFinite(q) || q <= 0.0) {
                        yield RouteResult.reject(RejectCode.INVALID_ARGS, "invalid_q");
                    }
                }
                if (p.containsKey("filterType") && p.get("filterType") != null) {
                    String ft = StrictJson.requireString(p, "filterType").trim();
                    if (!ft.isEmpty()) {
                        EqBand.FilterType.valueOf(ft);
                    }
                }
                yield RouteResult.ok();
            }
            case "EDIT_OWN_PREAMP", "EDIT_OTHERS_PREAMP" -> {
                double preamp = StrictJson.requireDouble(p, "preampDb");
                if (!Double.isFinite(preamp)) {
                    yield RouteResult.reject(RejectCode.INVALID_ARGS, "non_finite_preamp");
                }
                yield RouteResult.ok();
            }
            case "RESET_OTHERS" -> RouteResult.ok();
            case "SET_BYPASS", "SET_BYPASS_EMITTER" -> {
                if (p.containsKey("bypass") && p.get("bypass") != null) {
                    StrictJson.requireBoolean(p, "bypass");
                } else if (p.containsKey("bypassEmitterEq") && p.get("bypassEmitterEq") != null) {
                    StrictJson.requireBoolean(p, "bypassEmitterEq");
                } else {
                    yield RouteResult.reject(RejectCode.INVALID_ARGS, "missing_bypass_flag");
                }
                yield RouteResult.ok();
            }
            default -> RouteResult.reject(RejectCode.INVALID_ARGS, "bad_eq_action");
        };
    }

    private RouteResult validateVolumeUpdate(Map<String, Object> p) {
        long seq = StrictJson.requireLong(p, "seq");
        if (seq < 0L) {
            return RouteResult.reject(RejectCode.INVALID_ARGS, "negative_seq");
        }
        double own = StrictJson.requireDouble(p, "ownVolume");
        double others = StrictJson.requireDouble(p, "othersVolume");
        if (!Double.isFinite(own) || !Double.isFinite(others)) {
            return RouteResult.reject(RejectCode.INVALID_ARGS, "non_finite_volume");
        }
        return RouteResult.ok();
    }

    private RouteResult validateHeadbangToggle(Map<String, Object> p) {
        StrictJson.requireBoolean(p, "enabled");
        return RouteResult.ok();
    }

    private RouteResult validateCoverRefetch(Map<String, Object> p) {
        requireNonBlankString(p, "trackId", 128);
        validateOptionalString(p, "query", 256);
        return RouteResult.ok();
    }

    private RouteResult validateGrabTrack(UUID actorUuid, boolean isAdmin, Map<String, Object> p) {
        String sessionId = validateOptionalString(p, "sessionId", 128);
        String rawOwner = validateOptionalString(p, "ownerUuid", 64);
        validateOptionalString(p, "trackId", 128);
        UUID targetOwner = null;
        if (!rawOwner.isBlank()) {
            targetOwner = parseUuidOrNull(rawOwner);
            if (targetOwner == null) {
                return RouteResult.reject(RejectCode.INVALID_ARGS, "bad_owner_uuid");
            }
        }
        if (p.containsKey("autoPlay") && p.get("autoPlay") != null) {
            StrictJson.requireBoolean(p, "autoPlay");
        }
        if (p.containsKey("playNow") && p.get("playNow") != null) {
            StrictJson.requireBoolean(p, "playNow");
        }
        // JB-30: Enforce same-world & audible-range authorization EVEN with explicit sessionId / ownerUuid
        if (!authOracle.canGrabTrack(actorUuid, isAdmin, sessionId, targetOwner)) {
            return RouteResult.reject(RejectCode.UNAUTHORIZED, "grab_not_in_range");
        }
        return RouteResult.ok();
    }

    private RouteResult validateRequestLibrary(Map<String, Object> p) {
        if (p.containsKey("page") && p.get("page") != null) {
            int page = StrictJson.requireInt(p, "page");
            if (page < 0) {
                return RouteResult.reject(RejectCode.INVALID_ARGS, "negative_page");
            }
        }
        return RouteResult.ok();
    }

    private RouteResult validateRequestCoverToken(UUID actorUuid, Map<String, Object> p) {
        String hash = StrictJson.requireString(p, "hash");
        if (!JukeboxToken.isValidSha256Hex(hash)) {
            return RouteResult.reject(RejectCode.INVALID_ARGS, "bad_cover_hash");
        }
        if (!authOracle.canViewCoverHash(actorUuid, hash)) {
            return RouteResult.reject(RejectCode.UNAUTHORIZED, "cover_not_visible");
        }
        return RouteResult.ok();
    }

    private RouteResult validateSyncListen(Map<String, Object> p) {
        String rawHost = requireNonBlankString(p, "hostUuid", 64);
        if (parseUuidOrNull(rawHost) == null) {
            return RouteResult.reject(RejectCode.INVALID_ARGS, "bad_host_uuid");
        }
        return RouteResult.ok();
    }

    private RouteResult validateSyncAllowToggle(Map<String, Object> p) {
        StrictJson.requireBoolean(p, "allow");
        return RouteResult.ok();
    }

    private RouteResult checkOptionalInstanceAuth(UUID actorUuid, boolean isAdmin, Map<String, Object> p) {
        if (!p.containsKey("instanceId") || p.get("instanceId") == null) {
            return RouteResult.ok();
        }
        String rawInst = StrictJson.requireString(p, "instanceId").trim();
        if (rawInst.isEmpty()) {
            return RouteResult.ok();
        }
        UUID instId = parseUuidOrNull(rawInst);
        if (instId == null) {
            return RouteResult.reject(RejectCode.INVALID_ARGS, "bad_instance_id");
        }
        if (!authOracle.canControlInstance(actorUuid, isAdmin, instId)) {
            return RouteResult.reject(RejectCode.UNAUTHORIZED, "not_instance_owner");
        }
        return RouteResult.ok();
    }

    private static String requireNonBlankString(Map<String, Object> p, String key, int maxLen) {
        String value = StrictJson.requireString(p, key).trim();
        if (value.isEmpty() || value.length() > maxLen) {
            throw new IllegalArgumentException("Invalid string field: " + key);
        }
        return value;
    }

    private static String validateOptionalString(Map<String, Object> p, String key, int maxLen) {
        if (!p.containsKey(key) || p.get(key) == null) {
            return "";
        }
        String value = StrictJson.requireString(p, key).trim();
        if (value.length() > maxLen) {
            throw new IllegalArgumentException("String field too long: " + key);
        }
        return value;
    }

    private static UUID parseUuidOrNull(String raw) {
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
