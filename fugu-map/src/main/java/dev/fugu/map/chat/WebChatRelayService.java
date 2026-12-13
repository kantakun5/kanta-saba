package dev.fugu.map.chat;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;

/**
 * Web-origin global chat relay (B-242e).
 *
 * <p>This class deliberately references only fugu-map-local types ({@link MapChatBridgePort},
 * {@link WebChatSendOutcome}) — never the optional DiscordHub SPI types directly — so it loads
 * and runs its fail-closed fallback even when the SPI class is absent from the classpath
 * (B-242e Round 1, E-P1-05). The plugin supplies the <em>attached</em> bridge port (listener
 * registration completed, still the ServicesManager-latest instance); a {@code null} port means
 * fallback mode.
 *
 * <p>With a port present, sends are delegated wholesale to it — that implementation owns
 * emoji-permission enforcement, Discord delivery with {@code allowedMentions=[]}, and the relay
 * notification that pushes the message to the gateway. This service adds no extra broadcast or
 * gateway push in that path, so no message is ever doubled.
 *
 * <p>Without a port (standalone {@code FuguMap} environment), an equivalent fail-closed fallback
 * runs: sanitize (control characters and {@code §}/{@code &} decorations stripped, CR/LF turned
 * into spaces, 256-char truncation, empty rejected), unknown-sender/BAN/mute checks, token bucket
 * (burst 3, 5 per 10 seconds, capped at 10,000 buckets with idle eviction), then a single
 * {@link Component#text(String)}-only MC broadcast plus one gateway chat push. The fallback never
 * fires a player chat event and never dispatches commands, so it cannot loop back into the
 * MC-to-web fallback listener.
 */
public final class WebChatRelayService {

    public static final int MAX_MESSAGE_CHARS = 256;
    public static final int MAX_SENDER_NAME_CHARS = 32;
    public static final int TOKEN_BURST = 3;
    public static final int TOKENS_PER_WINDOW = 5;
    public static final long WINDOW_MS = 10_000L;
    public static final int MAX_BUCKETS = 10_000;

    private static final Logger LOG = Logger.getLogger(WebChatRelayService.class.getName());

    /** MC broadcast port; production delegates to {@code Bukkit.broadcast(Component)}. */
    @FunctionalInterface
    public interface McBroadcaster {
        void broadcast(Component message);
    }

    /** Gateway chat-push port; production delegates to the internal gateway server. */
    @FunctionalInterface
    public interface GatewayChatPusher {
        boolean pushChatBroadcast(String source, String senderName, String message, long timestampMs);
    }

    /** Token bucket: capacity {@link #TOKEN_BURST}, refill {@link #TOKENS_PER_WINDOW} per window. */
    static final class TokenBucket {
        private double tokens = TOKEN_BURST;
        private long lastRefillMs;
        private volatile long lastAccessMs;

        TokenBucket(long nowMs) {
            this.lastRefillMs = nowMs;
            this.lastAccessMs = nowMs;
        }

        synchronized boolean tryAcquire(long nowMs) {
            lastAccessMs = nowMs;
            if (nowMs > lastRefillMs) {
                double refill = (nowMs - lastRefillMs) * (TOKENS_PER_WINDOW / (double) WINDOW_MS);
                tokens = Math.min(TOKEN_BURST, tokens + refill);
                lastRefillMs = nowMs;
            }
            if (tokens >= 1.0d) {
                tokens -= 1.0d;
                return true;
            }
            return false;
        }
    }

    private final Supplier<MapChatBridgePort> spiSupplier;
    private final McBroadcaster mcBroadcaster;
    private final GatewayChatPusher gatewayPusher;
    private final Predicate<UUID> banChecker;
    private final Predicate<UUID> muteChecker;
    private final ConcurrentHashMap<String, TokenBucket> buckets = new ConcurrentHashMap<>();

    public WebChatRelayService(Supplier<MapChatBridgePort> spiSupplier,
            McBroadcaster mcBroadcaster, GatewayChatPusher gatewayPusher, Predicate<UUID> banChecker) {
        this(spiSupplier, mcBroadcaster, gatewayPusher, banChecker, null);
    }

    /**
     * @param spiSupplier supplies the optional attached bridge port ({@code null} = fallback mode;
     *                    consulted per send so hot-plug of the hub takes effect immediately)
     * @param banChecker  Minecraft-BAN probe ({@code FuguIdentityLookupService.isMinecraftBanned})
     * @param muteChecker optional extra mute probe for fallback mode (e.g. bridge-based)
     */
    public WebChatRelayService(Supplier<MapChatBridgePort> spiSupplier,
            McBroadcaster mcBroadcaster, GatewayChatPusher gatewayPusher,
            Predicate<UUID> banChecker, Predicate<UUID> muteChecker) {
        this.spiSupplier = spiSupplier;
        this.mcBroadcaster = mcBroadcaster;
        this.gatewayPusher = gatewayPusher;
        this.banChecker = banChecker == null ? uuid -> false : banChecker;
        this.muteChecker = muteChecker == null ? uuid -> false : muteChecker;
    }

    /**
     * Handles one web-origin chat message. With a bridge port present this is a pure delegation;
     * without it the fail-closed fallback described above runs.
     */
    public WebChatSendOutcome send(UUID senderUuid, String senderName,
            String message, long nowMs) {
        MapChatBridgePort spi = suppliedSpi();
        if (spi != null) {
            try {
                WebChatSendOutcome result =
                        spi.sendFromWeb(senderUuid, senderName, message, nowMs);
                return result == null
                        ? WebChatSendOutcome.rejected("chat_unavailable")
                        : result;
            } catch (RuntimeException | LinkageError ex) {
                LOG.warning("chat bridge sendFromWeb failed: " + ex.getMessage());
                return WebChatSendOutcome.rejected("chat_unavailable");
            }
        }
        return sendFallback(senderUuid, senderName, message, nowMs);
    }

    /** Alias of {@link #send} mirroring the bridge method name. */
    public WebChatSendOutcome sendFromWeb(UUID senderUuid, String senderName,
            String message, long nowMs) {
        return send(senderUuid, senderName, message, nowMs);
    }

    private WebChatSendOutcome sendFallback(UUID senderUuid, String senderName,
            String message, long nowMs) {
        String safeName = sanitizeSenderName(senderName);
        String sanitized = sanitizeMessage(message);
        if (sanitized.isEmpty()) {
            return WebChatSendOutcome.rejected("empty_message");
        }
        if (isBanned(senderUuid)) {
            return WebChatSendOutcome.rejected("sender_banned");
        }
        // Fail-closed (E-P2-08): an authenticated web sender always has a UUID; without one we
        // cannot attribute mute/rate state, so reject exactly like a muted sender.
        if (senderUuid == null || isMuted(senderUuid)) {
            return WebChatSendOutcome.rejected("sender_muted");
        }
        if (!tryAcquire(senderUuid, safeName, nowMs)) {
            return WebChatSendOutcome.rejected("rate_limited");
        }
        if (mcBroadcaster != null) {
            try {
                mcBroadcaster.broadcast(Component.text("[Web] " + safeName + ": " + sanitized));
            } catch (RuntimeException | LinkageError ex) {
                LOG.warning("web chat MC broadcast failed: " + ex.getMessage());
            }
        }
        if (gatewayPusher != null) {
            try {
                gatewayPusher.pushChatBroadcast("WEB", safeName, sanitized, nowMs);
            } catch (RuntimeException | LinkageError ex) {
                LOG.warning("web chat gateway push failed: " + ex.getMessage());
            }
        }
        return WebChatSendOutcome.ok(sanitized);
    }

    /**
     * {@code Ban} (identity lookup) ∪ {@code Muted} (bridge {@code isMutedForChat} or the
     * configured mute probe). A {@code null} UUID is never muted/banned here (send paths reject
     * it fail-closed separately). Throwing probes fail open to {@code false} (the soft dependency
     * is absent/broken, matching the whisper service).
     */
    public boolean isMutedOrBanned(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        return isBanned(uuid) || isMuted(uuid);
    }

    private boolean isBanned(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        try {
            return banChecker.test(uuid);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private boolean isMuted(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        try {
            if (muteChecker.test(uuid)) {
                return true;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // fall through to the bridge probe
        }
        MapChatBridgePort spi = suppliedSpi();
        if (spi != null) {
            try {
                return spi.isMutedForChat(uuid);
            } catch (RuntimeException | LinkageError ex) {
                return false;
            }
        }
        return false;
    }

    private MapChatBridgePort suppliedSpi() {
        if (spiSupplier == null) {
            return null;
        }
        try {
            return spiSupplier.get();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private boolean tryAcquire(UUID senderUuid, String safeName, long nowMs) {
        if (buckets.size() >= MAX_BUCKETS) {
            cleanupIdleBuckets(nowMs);
        }
        String key = senderUuid != null
                ? "u:" + senderUuid
                : "n:" + safeName.toLowerCase(Locale.ROOT);
        if (!buckets.containsKey(key) && buckets.size() >= MAX_BUCKETS) {
            return false; // still full after idle eviction: fail closed
        }
        TokenBucket bucket = buckets.computeIfAbsent(key, k -> new TokenBucket(nowMs));
        return bucket.tryAcquire(nowMs);
    }

    /** Evicts token buckets idle for over two windows (bounds memory under identity floods). */
    void cleanupIdleBuckets(long nowMs) {
        long cutoff = nowMs - WINDOW_MS * 2L;
        Iterator<Map.Entry<String, TokenBucket>> it = buckets.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().lastAccessMs < cutoff) {
                it.remove();
            }
        }
    }

    /** Visible for tests: current number of tracked token buckets. */
    int bucketCount() {
        return buckets.size();
    }

    /**
     * Sanitizes a chat message: CR/LF become spaces, other ISO controls are dropped, legacy
     * {@code §x} / {@code §.} and {@code &}-code decorations are stripped (the following code
     * character is consumed too, which also neutralizes {@code §x§r§r…} hex sequences), then the
     * result is trimmed and truncated to {@link #MAX_MESSAGE_CHARS}. A bare {@code &} that does
     * not introduce a code is kept as plain text.
     */
    public static String sanitizeMessage(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\r' || c == '\n') {
                out.append(' ');
                continue;
            }
            if (Character.isISOControl(c)) {
                continue;
            }
            if (c == '§') {
                if (i + 1 < raw.length()) {
                    i++; // also drop the following code char
                }
                continue;
            }
            if (c == '&' && i + 1 < raw.length() && isLegacyCode(raw.charAt(i + 1))) {
                i++; // also drop the following code char
                continue;
            }
            out.append(c);
        }
        String cleaned = out.toString().strip();
        if (cleaned.length() > MAX_MESSAGE_CHARS) {
            cleaned = cleaned.substring(0, MAX_MESSAGE_CHARS);
        }
        return cleaned;
    }

    /** Sanitizes a sender display name (message rules, {@link #MAX_SENDER_NAME_CHARS}, blank = {@code "?"}). */
    public static String sanitizeSenderName(String raw) {
        String cleaned = sanitizeMessage(raw);
        if (cleaned.length() > MAX_SENDER_NAME_CHARS) {
            cleaned = cleaned.substring(0, MAX_SENDER_NAME_CHARS).strip();
        }
        return cleaned.isEmpty() ? "?" : cleaned;
    }

    private static boolean isLegacyCode(char c) {
        char l = Character.toLowerCase(c);
        return (l >= '0' && l <= '9') || (l >= 'a' && l <= 'f') || (l >= 'k' && l <= 'o') || l == 'r' || l == 'x';
    }
}
