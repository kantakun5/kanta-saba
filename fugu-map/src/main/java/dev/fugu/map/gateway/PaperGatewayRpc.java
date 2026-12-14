package dev.fugu.map.gateway;

import dev.fugu.api.map.FuguIdentityLookupService;
import dev.fugu.api.map.JukeboxMapSnapshotSpi;
import dev.fugu.map.chat.MapChatBridgePort;
import dev.fugu.map.chat.WebChatSendOutcome;
import dev.fugu.map.config.FuguMapConfig;
import dev.fugu.map.visibility.PlayerVisibilityTracker;
import dev.fugu.map.whisper.UnifiedWhisperService;
import dev.fugu.map.whisper.WebViewerRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Paper-side RPC method set behind {@link InternalGatewayServer} (FMG1 RPC_REQUEST/RPC_RESPONSE).
 *
 * <p>Methods (payload is the field map of {@link GatewayPayloadCodec}):
 * <ul>
 *   <li>{@code identity.memberCheck} — OAuth member gate inputs: fields {@code discordId} and/or
 *       {@code mcUuid}; returns {@code ok, linked, status, mcUuid, mcName, discordId, discordName, banned}.</li>
 *   <li>{@code identity.resolveByDiscord} — {@code discordId} -&gt; same resolution fields.</li>
 *   <li>{@code jukebox.snapshot} — active sessions as {@code count} + {@code session.N.*} fields.</li>
 *   <li>{@code jukebox.mintToken} — {@code viewerUuid, sessionId, kind(AUDIO|COVER)} -&gt;
 *       {@code ok, allowed, token, targetHash, expiresAtMs, denialReason}. Tokens are short-lived
 *       and must never be forwarded to browsers by the gateway.</li>
 *   <li>{@code web.viewers} — authenticated web viewers as {@code count} + {@code viewer.N.uuid/name}.</li>
 *   <li>{@code web.viewerJoin}/{@code web.viewerLeave}/{@code web.viewersSync} — viewer registry
 *       pushes from the gateway (UUID + sanitized name; leave also forgets whisper state).</li>
 *   <li>{@code whisper.fromWeb} — {@code senderName, senderUuid?, targetName, targetUuid?, message}
 *       delivered via {@link UnifiedWhisperService#deliverFromWeb}.</li>
 *   <li>{@code whisper.replyFromWeb} — {@code senderUuid?, senderName, message} delivered via
 *       {@link UnifiedWhisperService#replyFromWeb} (web-side {@code /r}).</li>
 *   <li>{@code chat.fromWeb} — {@code senderUuid?, senderName, message} handed to the detailed
 *       {@link WebChatHandler} when present (SPI delegation / fallback relay), otherwise to the
 *       legacy {@link WebChatBroadcaster}; without either it returns
 *       {@code ok=false, error=chat_unavailable}. Returns {@code ok, error, renderedMessage}.</li>
 *   <li>{@code chat.emojis} — {@code viewerUuid?} -&gt; {@code ok, version, all.chunkCount/all.chunk.N,
 *       usable.chunkCount/usable.chunk.N} from the local {@link MapChatBridgePort}; fail-closed empty
 *       catalog ({@code ok=true, version="", chunkCount=0}) when no bridge port is attached. This
 *       class references only fugu-map-local chat types, never the optional SPI types directly.</li>
 * </ul>
 * All SPI suppliers may return {@code null} (soft dependency absent) — every method then fails
 * closed with {@code ok=false} instead of throwing.
 */
public final class PaperGatewayRpc implements InternalGatewayServer.RpcDispatcher {

    public static final String METHOD_IDENTITY_MEMBER_CHECK = "identity.memberCheck";
    public static final String METHOD_IDENTITY_RESOLVE = "identity.resolveByDiscord";
    public static final String METHOD_JUKEBOX_SNAPSHOT = "jukebox.snapshot";
    public static final String METHOD_JUKEBOX_MINT_TOKEN = "jukebox.mintToken";
    public static final String METHOD_WEB_VIEWERS = "web.viewers";
    public static final String METHOD_WEB_VIEWER_JOIN = "web.viewerJoin";
    public static final String METHOD_WEB_VIEWER_LEAVE = "web.viewerLeave";
    public static final String METHOD_WEB_VIEWERS_SYNC = "web.viewersSync";
    public static final String METHOD_WHISPER_FROM_WEB = "whisper.fromWeb";
    public static final String METHOD_CHAT_FROM_WEB = "chat.fromWeb";
    public static final String METHOD_CHAT_EMOJIS = "chat.emojis";
    public static final String METHOD_WHISPER_REPLY_FROM_WEB = "whisper.replyFromWeb";
    public static final String METHOD_WHISPER_DELIVER = "whisper.deliver";
    public static final int MAX_JUKEBOX_SESSIONS = 12;
    /**
     * Per-set emoji chunk cap for {@code chat.emojis} responses: with a viewer, {@code all} and
     * {@code usable} are each capped at this many chunks (≤12,000B each), so the encoded RPC
     * response structurally stays within the FMG1 payload budget and can never degrade to
     * {@code rpc_response_too_large}.
     */
    public static final int MAX_EMOJI_CHUNKS_PER_SET = 10;

    /**
     * Runs a task on the Paper main thread (production: the plugin's fail-closed helper;
     * tests: direct execution). Gateway socket threads must never touch Bukkit directly.
     */
    @FunctionalInterface
    public interface MainThreadCaller {
        <T> T callOnMainThread(Callable<T> task, T fallback);
    }

    public static final MainThreadCaller DIRECT_CALLER = new MainThreadCaller() {
        @Override
        public <T> T callOnMainThread(Callable<T> task, T fallback) {
            try {
                T result = task.call();
                return result == null ? fallback : result;
            } catch (Exception | LinkageError ex) {
                return fallback;
            }
        }
    };

    /** Optional global web-chat sink (Wave 5); absent by default. */
    @FunctionalInterface
    public interface WebChatBroadcaster {
        boolean broadcast(String senderName, String message, long nowMs);
    }

    /**
     * Detailed web-chat send port (B-242e): receives the authenticated sender UUID/name and the
     * raw message and returns the local {@link WebChatSendOutcome} (accepted + rendered text, or
     * a rejection code). When set, it takes priority over the legacy {@link WebChatBroadcaster}.
     */
    @FunctionalInterface
    public interface WebChatHandler {
        WebChatSendOutcome send(UUID senderUuid, String senderName, String message, long nowMs);
    }

    private final Supplier<FuguIdentityLookupService> identitySupplier;
    private final Supplier<JukeboxMapSnapshotSpi> jukeboxSupplier;
    private final UnifiedWhisperService whisperService;
    private final WebViewerRegistry webViewers;
    private final WebChatBroadcaster webChatBroadcaster;
    private final LongSupplier clockMs;
    private final Supplier<FuguMapConfig> configSupplier;
    private final Supplier<PlayerVisibilityTracker> trackerSupplier;
    private final MainThreadCaller mainCaller;
    private final Predicate<UUID> mcOnlineChecker;
    private volatile WebChatHandler webChatHandler;
    private volatile Supplier<MapChatBridgePort> mapChatBridgePortSupplier;

    public PaperGatewayRpc(Supplier<FuguIdentityLookupService> identitySupplier,
            Supplier<JukeboxMapSnapshotSpi> jukeboxSupplier,
            UnifiedWhisperService whisperService, WebViewerRegistry webViewers) {
        this(identitySupplier, jukeboxSupplier, whisperService, webViewers, null, System::currentTimeMillis,
                null, null, DIRECT_CALLER, null, null, null);
    }

    public PaperGatewayRpc(Supplier<FuguIdentityLookupService> identitySupplier,
            Supplier<JukeboxMapSnapshotSpi> jukeboxSupplier, UnifiedWhisperService whisperService,
            WebViewerRegistry webViewers, WebChatBroadcaster webChatBroadcaster, LongSupplier clockMs) {
        this(identitySupplier, jukeboxSupplier, whisperService, webViewers, webChatBroadcaster, clockMs,
                null, null, DIRECT_CALLER, null, null, null);
    }

    public PaperGatewayRpc(Supplier<FuguIdentityLookupService> identitySupplier,
            Supplier<JukeboxMapSnapshotSpi> jukeboxSupplier, UnifiedWhisperService whisperService,
            WebViewerRegistry webViewers, WebChatBroadcaster webChatBroadcaster, LongSupplier clockMs,
            Supplier<FuguMapConfig> configSupplier, Supplier<PlayerVisibilityTracker> trackerSupplier,
            MainThreadCaller mainCaller) {
        this(identitySupplier, jukeboxSupplier, whisperService, webViewers, webChatBroadcaster, clockMs,
                configSupplier, trackerSupplier, mainCaller, null, null, null);
    }

    public PaperGatewayRpc(Supplier<FuguIdentityLookupService> identitySupplier,
            Supplier<JukeboxMapSnapshotSpi> jukeboxSupplier, UnifiedWhisperService whisperService,
            WebViewerRegistry webViewers, WebChatBroadcaster webChatBroadcaster, LongSupplier clockMs,
            Supplier<FuguMapConfig> configSupplier, Supplier<PlayerVisibilityTracker> trackerSupplier,
            MainThreadCaller mainCaller, Predicate<UUID> mcOnlineChecker) {
        this(identitySupplier, jukeboxSupplier, whisperService, webViewers, webChatBroadcaster, clockMs,
                configSupplier, trackerSupplier, mainCaller, mcOnlineChecker, null, null);
    }

    /** Convenience constructor wiring only the detailed web-chat handler and the chat SPI supplier. */
    public PaperGatewayRpc(Supplier<FuguIdentityLookupService> identitySupplier,
            Supplier<JukeboxMapSnapshotSpi> jukeboxSupplier, UnifiedWhisperService whisperService,
            WebViewerRegistry webViewers, WebChatHandler webChatHandler,
            Supplier<MapChatBridgePort> mapChatBridgePortSupplier) {
        this(identitySupplier, jukeboxSupplier, whisperService, webViewers, null, System::currentTimeMillis,
                null, null, DIRECT_CALLER, null, webChatHandler, mapChatBridgePortSupplier);
    }

    public PaperGatewayRpc(Supplier<FuguIdentityLookupService> identitySupplier,
            Supplier<JukeboxMapSnapshotSpi> jukeboxSupplier, UnifiedWhisperService whisperService,
            WebViewerRegistry webViewers, WebChatBroadcaster webChatBroadcaster, LongSupplier clockMs,
            Supplier<FuguMapConfig> configSupplier, Supplier<PlayerVisibilityTracker> trackerSupplier,
            MainThreadCaller mainCaller, Predicate<UUID> mcOnlineChecker,
            WebChatHandler webChatHandler, Supplier<MapChatBridgePort> mapChatBridgePortSupplier) {
        this.identitySupplier = identitySupplier;
        this.jukeboxSupplier = jukeboxSupplier;
        this.whisperService = whisperService;
        this.webViewers = webViewers;
        this.webChatBroadcaster = webChatBroadcaster;
        this.clockMs = clockMs == null ? System::currentTimeMillis : clockMs;
        this.configSupplier = configSupplier;
        this.trackerSupplier = trackerSupplier;
        this.mainCaller = mainCaller == null ? DIRECT_CALLER : mainCaller;
        this.mcOnlineChecker = mcOnlineChecker == null ? uuid -> false : mcOnlineChecker;
        this.webChatHandler = webChatHandler;
        this.mapChatBridgePortSupplier = mapChatBridgePortSupplier;
    }

    /** Late-binds the detailed web-chat handler (takes priority over the legacy broadcaster). */
    public void setWebChatHandler(WebChatHandler webChatHandler) {
        this.webChatHandler = webChatHandler;
    }

    /** Late-binds the chat-bridge port supplier used by {@code chat.emojis}. */
    public void setMapChatBridgePortSupplier(Supplier<MapChatBridgePort> mapChatBridgePortSupplier) {
        this.mapChatBridgePortSupplier = mapChatBridgePortSupplier;
    }

    @Override
    public Map<String, String> dispatch(String method, Map<String, String> fields) {
        Map<String, String> in = fields == null ? Map.of() : fields;
        String m = method == null ? "" : method;
        // Bukkit-touching handlers run on the Paper main thread; the viewer-registry
        // methods only touch the thread-safe registry and run inline on the socket thread.
        return switch (m) {
            case METHOD_WEB_VIEWERS -> webViewersList();
            case METHOD_WEB_VIEWER_JOIN -> webViewerJoin(in);
            case METHOD_WEB_VIEWER_LEAVE -> webViewerLeave(in);
            case METHOD_WEB_VIEWERS_SYNC -> webViewersSync(in);
            case METHOD_IDENTITY_MEMBER_CHECK, METHOD_IDENTITY_RESOLVE, METHOD_JUKEBOX_SNAPSHOT,
                    METHOD_JUKEBOX_MINT_TOKEN, METHOD_WHISPER_FROM_WEB, METHOD_CHAT_FROM_WEB,
                    METHOD_CHAT_EMOJIS, METHOD_WHISPER_REPLY_FROM_WEB ->
                mainCaller.callOnMainThread(() -> dispatchOnMainThread(m, in), error("main_thread_unavailable"));
            default -> error("unknown_method");
        };
    }

    private Map<String, String> dispatchOnMainThread(String method, Map<String, String> in) {
        return switch (method) {
            case METHOD_IDENTITY_MEMBER_CHECK -> identityMemberCheck(in);
            case METHOD_IDENTITY_RESOLVE -> identityResolve(in);
            case METHOD_JUKEBOX_SNAPSHOT -> jukeboxSnapshot(in);
            case METHOD_JUKEBOX_MINT_TOKEN -> jukeboxMintToken(in);
            case METHOD_WHISPER_FROM_WEB -> whisperFromWeb(in);
            case METHOD_CHAT_FROM_WEB -> chatFromWeb(in);
            case METHOD_CHAT_EMOJIS -> chatEmojis(in);
            case METHOD_WHISPER_REPLY_FROM_WEB -> whisperReplyFromWeb(in);
            default -> error("unknown_method");
        };
    }

    private FuguMapConfig config() {
        FuguMapConfig config = supplied(configSupplier);
        return config == null ? FuguMapConfig.defaults() : config;
    }

    private PlayerVisibilityTracker tracker() {
        return supplied(trackerSupplier);
    }

    private Map<String, String> identityMemberCheck(Map<String, String> in) {
        FuguIdentityLookupService identity = supplied(identitySupplier);
        if (identity == null) {
            return error("identity_unavailable");
        }
        String discordId = value(in, "discordId");
        String mcUuidRaw = value(in, "mcUuid");
        Map<String, String> out = new LinkedHashMap<>();
        out.put("ok", "true");
        boolean linked = false;
        boolean banned = false;
        if (!discordId.isEmpty()) {
            FuguIdentityLookupService.MinecraftIdentityResolution res =
                    identity.resolveMinecraftByDiscordId(discordId);
            putResolution(out, res);
            out.put("discordId", discordId);
            linked = res.status() == FuguIdentityLookupService.IdentityLookupStatus.LINKED
                    && identity.isGuildMember(discordId);
            if (res.mcUuid().isPresent()) {
                banned = identity.isMinecraftBanned(res.mcUuid().get());
            }
        } else if (!mcUuidRaw.isEmpty()) {
            Optional<UUID> uuid = parseUuid(mcUuidRaw);
            if (uuid.isEmpty()) {
                return error("invalid_mc_uuid");
            }
            Optional<String> discord = identity.resolveDiscordByMinecraftUuid(uuid.get());
            banned = identity.isMinecraftBanned(uuid.get());
            out.put("status", banned
                    ? FuguIdentityLookupService.IdentityLookupStatus.BANNED.name()
                    : discord.isPresent()
                            ? FuguIdentityLookupService.IdentityLookupStatus.LINKED.name()
                            : FuguIdentityLookupService.IdentityLookupStatus.UNLINKED.name());
            out.put("mcUuid", uuid.get().toString());
            out.put("discordId", discord.orElse(""));
            linked = discord.isPresent() && identity.isGuildMember(discord.get());
        } else {
            return error("missing_identity_key");
        }
        out.put("linked", Boolean.toString(linked && !banned));
        out.put("banned", Boolean.toString(banned));
        return out;
    }

    private Map<String, String> identityResolve(Map<String, String> in) {
        FuguIdentityLookupService identity = supplied(identitySupplier);
        if (identity == null) {
            return error("identity_unavailable");
        }
        String discordId = value(in, "discordId");
        if (discordId.isEmpty()) {
            return error("missing_identity_key");
        }
        Map<String, String> out = new LinkedHashMap<>();
        out.put("ok", "true");
        putResolution(out, identity.resolveMinecraftByDiscordId(discordId));
        out.put("discordId", discordId);
        out.put("guildMember", Boolean.toString(identity.isGuildMember(discordId)));
        return out;
    }

    private Map<String, String> jukeboxSnapshot(Map<String, String> in) {
        String viewerRawEarly = value(in, "viewerMcUuid");
        if (!viewerRawEarly.isEmpty() && parseUuid(viewerRawEarly).isEmpty()) {
            return error("invalid_viewer_uuid"); // never silently drop the viewer filter
        }
        JukeboxMapSnapshotSpi spi = supplied(jukeboxSupplier);
        Map<String, String> out = new LinkedHashMap<>();
        if (spi == null) {
            out.put("ok", "true");
            out.put("count", "0");
            out.put("unavailable", "true");
            return out;
        }
        FuguMapConfig cfg = config();
        String viewerRaw = value(in, "viewerMcUuid");
        if (!viewerRaw.isEmpty() && parseUuid(viewerRaw).isEmpty()) {
            return error("invalid_viewer_uuid"); // never silently drop the viewer filter
        }
        Optional<UUID> viewer = parseUuid(viewerRaw);
        PlayerVisibilityTracker tracker = viewer.isPresent() ? tracker() : null;
        List<JukeboxMapSnapshotSpi.JukeboxSessionSnapshot> sessions = new ArrayList<>();
        for (JukeboxMapSnapshotSpi.JukeboxSessionSnapshot s : spi.snapshotActiveSessions()) {
            if (s == null || !cfg.isMappedWorld(s.worldName())) {
                continue; // restricted-world sessions never leave Paper
            }
            if (viewer.isPresent() && (tracker == null || !tracker.canViewJukeboxSession(viewer.get(), s))) {
                continue; // per-viewer visibility (fail-closed without a tracker)
            }
            sessions.add(s);
            if (sessions.size() >= MAX_JUKEBOX_SESSIONS) {
                break; // field-budget cap (256 fields max on the wire)
            }
        }
        out.put("ok", "true");
        out.put("count", Integer.toString(sessions.size()));
        for (int i = 0; i < sessions.size(); i++) {
            var s = sessions.get(i);
            String p = "session." + i + ".";
            out.put(p + "sessionId", s.sessionId());
            out.put(p + "mode", s.mode().name());
            out.put(p + "ownerUuid", s.ownerUuid().toString());
            out.put(p + "ownerName", s.ownerName());
            out.put(p + "world", s.worldName());
            out.put(p + "x", Double.toString(s.x()));
            out.put(p + "y", Double.toString(s.y()));
            out.put(p + "z", Double.toString(s.z()));
            out.put(p + "maxRange", Double.toString(s.maxRange()));
            out.put(p + "title", s.trackTitle());
            out.put(p + "artist", s.artist());
            out.put(p + "audioHash", s.audioHash());
            out.put(p + "coverHash", s.coverHash());
            out.put(p + "positionMs", Long.toString(s.positionMs()));
            out.put(p + "durationMs", Long.toString(s.durationMs()));
            out.put(p + "paused", Boolean.toString(s.paused()));
        }
        return out;
    }

    private Map<String, String> jukeboxMintToken(Map<String, String> in) {
        JukeboxMapSnapshotSpi spi = supplied(jukeboxSupplier);
        if (spi == null) {
            return error("jukebox_unavailable");
        }
        Optional<UUID> viewer = parseUuid(value(in, "viewerUuid"));
        String sessionId = value(in, "sessionId");
        JukeboxMapSnapshotSpi.JukeboxMediaKind kind;
        try {
            kind = JukeboxMapSnapshotSpi.JukeboxMediaKind.valueOf(
                    value(in, "kind").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return error("invalid_kind");
        }
        if (viewer.isEmpty() || sessionId.isEmpty()) {
            return error("missing_token_fields");
        }
        // Fail-closed visibility gate BEFORE any token is minted: the session must exist,
        // live in a mapped world, and be viewable by this viewer per the tracker
        // (denies restricted worlds and non-public BACKPACK sessions).
        JukeboxMapSnapshotSpi.JukeboxSessionSnapshot session = null;
        for (JukeboxMapSnapshotSpi.JukeboxSessionSnapshot candidate : spi.snapshotActiveSessions()) {
            if (candidate != null && sessionId.equals(candidate.sessionId())) {
                session = candidate;
                break;
            }
        }
        if (session == null) {
            return tokenDenied("session_not_found");
        }
        if (!config().isMappedWorld(session.worldName())) {
            return tokenDenied("restricted_world");
        }
        PlayerVisibilityTracker tracker = tracker();
        if (tracker == null || !tracker.canViewJukeboxSession(viewer.get(), session)) {
            return tokenDenied("visibility_denied");
        }
        JukeboxMapSnapshotSpi.JukeboxReadTokenResult result =
                spi.mintReadToken(viewer.get(), sessionId, kind, nowMs());
        Map<String, String> out = new LinkedHashMap<>();
        out.put("ok", "true");
        out.put("allowed", Boolean.toString(result.allowed()));
        out.put("denialReason", result.denialReason());
        out.put("token", result.allowed() ? result.bearerToken() : "");
        out.put("targetHash", result.targetHash());
        out.put("expiresAtMs", Long.toString(result.expiresAtMs()));
        return out;
    }

    private static Map<String, String> tokenDenied(String reason) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("ok", "true");
        out.put("allowed", "false");
        out.put("denialReason", reason);
        out.put("token", "");
        out.put("targetHash", "");
        out.put("expiresAtMs", "0");
        return out;
    }

    private Map<String, String> webViewerJoin(Map<String, String> in) {
        if (webViewers == null) {
            return error("viewers_unavailable");
        }
        Optional<UUID> uuid = parseUuid(value(in, "uuid"));
        String name = sanitizeViewerName(value(in, "name"));
        if (uuid.isEmpty() || name.isEmpty()) {
            return error("invalid_viewer");
        }
        webViewers.register(uuid.get(), name);
        Map<String, String> out = new LinkedHashMap<>();
        out.put("ok", "true");
        out.put("count", Integer.toString(webViewers.size()));
        return out;
    }

    private Map<String, String> webViewerLeave(Map<String, String> in) {
        Optional<UUID> uuid = parseUuid(value(in, "uuid"));
        if (uuid.isEmpty()) {
            return error("invalid_viewer");
        }
        if (webViewers != null) {
            webViewers.unregister(uuid.get());
        }
        // Only forget whisper state when the player is also offline on MC; a player who
        // closed the web map but stays in-game keeps their /r history and buckets.
        if (whisperService != null && !mcOnlineChecker.test(uuid.get())) {
            whisperService.forgetPlayer(uuid.get());
        }
        Map<String, String> out = new LinkedHashMap<>();
        out.put("ok", "true");
        out.put("count", Integer.toString(webViewers == null ? 0 : webViewers.size()));
        return out;
    }

    private Map<String, String> webViewersSync(Map<String, String> in) {
        if (webViewers == null) {
            return error("viewers_unavailable");
        }
        int count;
        try {
            count = Integer.parseInt(value(in, "count"));
        } catch (NumberFormatException ex) {
            return error("invalid_count");
        }
        if (count < 0 || count > 256) {
            return error("invalid_count");
        }
        webViewers.clear();
        int registered = 0;
        for (int i = 0; i < count; i++) {
            Optional<UUID> uuid = parseUuid(value(in, "viewer." + i + ".uuid"));
            String name = sanitizeViewerName(value(in, "viewer." + i + ".name"));
            if (uuid.isPresent() && !name.isEmpty()) {
                webViewers.register(uuid.get(), name);
                registered++;
            }
        }
        Map<String, String> out = new LinkedHashMap<>();
        out.put("ok", "true");
        out.put("count", Integer.toString(registered));
        return out;
    }

    private static String sanitizeViewerName(String raw) {
        String cleaned = UnifiedWhisperService.sanitize(raw);
        if (cleaned.length() > 64) {
            cleaned = cleaned.substring(0, 64);
        }
        return cleaned;
    }

    private Map<String, String> webViewersList() {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("ok", "true");
        if (webViewers == null) {
            out.put("count", "0");
            return out;
        }
        var viewers = webViewers.snapshot();
        out.put("count", Integer.toString(viewers.size()));
        for (int i = 0; i < viewers.size(); i++) {
            out.put("viewer." + i + ".uuid", viewers.get(i).uuid().toString());
            out.put("viewer." + i + ".name", viewers.get(i).name());
        }
        return out;
    }

    private Map<String, String> whisperFromWeb(Map<String, String> in) {
        if (whisperService == null) {
            return error("whisper_unavailable");
        }
        String senderName = value(in, "senderName");
        UUID senderUuid = parseUuid(value(in, "senderUuid")).orElse(null);
        String targetName = value(in, "targetName");
        UUID targetUuid = parseUuid(value(in, "targetUuid")).orElse(null);
        String message = value(in, "message");
        UnifiedWhisperService.WhisperResult result;
        if (targetUuid != null && targetName.isEmpty()) {
            result = whisperService.deliverFromWeb(senderUuid, senderName, targetUuid, "", message, nowMs());
        } else {
            result = whisperService.deliverFromWeb(senderUuid, senderName, targetUuid, targetName, message, nowMs());
        }
        return formatWhisperResult(result);
    }

    private Map<String, String> whisperReplyFromWeb(Map<String, String> in) {
        if (whisperService == null) {
            return error("whisper_unavailable");
        }
        UUID senderUuid = parseUuid(value(in, "senderUuid")).orElse(null);
        UnifiedWhisperService.WhisperResult result = whisperService.replyFromWeb(
                senderUuid, value(in, "senderName"), value(in, "message"), nowMs());
        return formatWhisperResult(result);
    }

    /** Shared {@code whisper.fromWeb} response format (also used by {@code whisper.replyFromWeb}). */
    private static Map<String, String> formatWhisperResult(UnifiedWhisperService.WhisperResult result) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("ok", Boolean.toString(result.status() == UnifiedWhisperService.Status.DELIVERED));
        out.put("status", result.status().name());
        out.put("deliveredMc", Boolean.toString(result.deliveredMc()));
        out.put("deliveredWeb", Boolean.toString(result.deliveredWeb()));
        out.put("webOnlyNotice", Boolean.toString(result.webOnlyNotice()));
        out.put("targetName", result.targetName());
        out.put("error", result.status() == UnifiedWhisperService.Status.DELIVERED ? "" : result.detail());
        return out;
    }

    private Map<String, String> chatFromWeb(Map<String, String> in) {
        UUID senderUuid = parseUuid(value(in, "senderUuid")).orElse(null);
        String senderName = value(in, "senderName");
        String message = value(in, "message");
        WebChatHandler handler = webChatHandler;
        if (handler != null) {
            WebChatSendOutcome result;
            try {
                result = handler.send(senderUuid, senderName, message, nowMs());
            } catch (RuntimeException | LinkageError ex) {
                return chatResult(false, "chat_unavailable", "");
            }
            if (result == null) {
                return chatResult(false, "chat_unavailable", "");
            }
            if (result.accepted()) {
                return chatResult(true, "", result.renderedMessage());
            }
            String errorCode = result.errorCode() == null || result.errorCode().isBlank()
                    ? "chat_rejected" : result.errorCode();
            return chatResult(false, errorCode, "");
        }
        if (webChatBroadcaster == null) {
            return chatResult(false, "chat_unavailable", "");
        }
        boolean sent = webChatBroadcaster.broadcast(senderName, message, nowMs());
        return sent ? chatResult(true, "", message) : chatResult(false, "chat_rejected", "");
    }

    private static Map<String, String> chatResult(boolean ok, String error, String renderedMessage) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("ok", Boolean.toString(ok));
        out.put("error", error == null ? "" : error);
        out.put("renderedMessage", renderedMessage == null ? "" : renderedMessage);
        return out;
    }

    private Map<String, String> chatEmojis(Map<String, String> in) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("ok", "true");
        MapChatBridgePort spi = supplied(mapChatBridgePortSupplier);
        if (spi == null) {
            // Fail-closed: no catalog is invented when no bridge port is attached.
            out.put("version", "");
            out.put("all.chunkCount", "0");
            out.put("usable.chunkCount", "0");
            return out;
        }
        String version = "";
        try {
            String suppliedVersion = spi.emojiCatalogVersion();
            version = suppliedVersion == null ? "" : suppliedVersion;
        } catch (RuntimeException | LinkageError ignored) {
            version = "";
        }
        out.put("version", version);
        // Spec (E-P1-04): an empty/omitted/unparseable viewerUuid never reaches the usable
        // snapshot — only "all" is returned and usable stays an explicit zero. With a valid
        // viewer, both sets are chunk-capped so the whole RPC response structurally fits the
        // FMG1 budget (see MAX_EMOJI_CHUNKS_PER_SET).
        UUID viewerUuid = parseUuid(value(in, "viewerUuid")).orElse(null);
        boolean viewerSpecified = viewerUuid != null;
        int allMaxChunks = viewerSpecified
                ? MAX_EMOJI_CHUNKS_PER_SET
                : GatewayPayloadCodec.MAX_EMOJI_CATALOG_CHUNKS;
        List<GatewayPayloadCodec.EmojiEntry> all;
        try {
            all = spi.snapshotAllEmojis();
        } catch (RuntimeException | LinkageError ignored) {
            all = List.of();
        }
        GatewayPayloadCodec.encodeEmojiCatalogChunks("all", all, out, allMaxChunks);
        if (!viewerSpecified) {
            out.put("usable.chunkCount", "0");
            return out;
        }
        List<GatewayPayloadCodec.EmojiEntry> usable;
        try {
            usable = spi.snapshotUsableEmojisFor(viewerUuid);
        } catch (RuntimeException | LinkageError ignored) {
            usable = List.of();
        }
        GatewayPayloadCodec.encodeEmojiCatalogChunks("usable", usable, out, MAX_EMOJI_CHUNKS_PER_SET);
        return out;
    }

    private static void putResolution(Map<String, String> out,
            FuguIdentityLookupService.MinecraftIdentityResolution res) {
        out.put("status", res.status().name());
        out.put("mcUuid", res.mcUuid().map(UUID::toString).orElse(""));
        out.put("mcName", res.mcName().orElse(""));
        out.put("discordName", res.discordName().orElse(""));
        out.put("detail", res.detail());
    }

    private static Map<String, String> error(String code) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("ok", "false");
        out.put("error", code);
        return out;
    }

    private static <T> T supplied(Supplier<T> supplier) {
        if (supplier == null) {
            return null;
        }
        try {
            return supplier.get();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static String value(Map<String, String> fields, String key) {
        String v = fields.get(key);
        return v == null ? "" : v;
    }

    private static Optional<UUID> parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(raw.trim()));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private long nowMs() {
        return Math.max(0L, clockMs.getAsLong());
    }
}
