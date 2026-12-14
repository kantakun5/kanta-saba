package dev.fugu.map.whisper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;

/**
 * Unified MC &lt;-&gt; Web whisper routing (B-242b, 5 rules):
 * <ol>
 *   <li>Target reachable on both MC and Web: deliver exactly once per channel, no duplicates.</li>
 *   <li>Target viewing the web map only: deliver to web and flag {@code webOnlyNotice} so the
 *       MC sender is shown {@code [Web閲覧中へ送信]}.</li>
 *   <li>Target nowhere: {@link Status#TARGET_NOT_FOUND}.</li>
 *   <li>{@code /r} replies to the most recent interlocutor regardless of MC/Web origin.</li>
 *   <li>Sanitization + token-bucket rate limit (burst 3, 5 per 10 seconds) and
 *       {@link Component#text(String)}-only output for MC delivery. Commands are never dispatched.</li>
 * </ol>
 * Target selectors ({@code @a}/{@code @p}/{@code @e}/{@code @r}/{@code @s}/...) are always refused.
 * All ports are null-tolerant (absent soft dependency = empty directory / no web delivery).
 */
public final class UnifiedWhisperService {

    public static final int MAX_MESSAGE_CHARS = 256;
    public static final int TOKEN_BURST = 3;
    public static final int TOKENS_PER_WINDOW = 5;
    public static final long WINDOW_MS = 10_000L;
    public static final int MAX_BUCKETS = 10_000;
    public static final String WEB_ONLY_NOTICE = "[Web閲覧中へ送信]";

    /** An online (or directory-known) Minecraft user. */
    public record McUser(UUID uuid, String name) {
        public McUser {
            Objects.requireNonNull(uuid, "uuid");
            Objects.requireNonNull(name, "name");
        }
    }

    /** Identity of one side of a whisper conversation. */
    public record Identity(UUID uuid, String name) {
        public Identity {
            Objects.requireNonNull(name, "name");
        }
    }

    /** MC online directory port (Bukkit-backed in production). */
    @FunctionalInterface
    public interface McPlayerDirectory {
        Optional<McUser> findOnlineByName(String name);

        default Optional<McUser> findOnlineByUuid(UUID uuid) {
            return Optional.empty();
        }
    }

    /** MC chat delivery port; production sends {@link Component} messages to Bukkit players. */
    @FunctionalInterface
    public interface McWhisperDelivery {
        void sendToMc(UUID playerUuid, Component message);
    }

    /** Web delivery port; production pushes through the internal gateway stream. */
    @FunctionalInterface
    public interface WebWhisperDelivery {
        boolean deliverToWeb(UUID targetUuid, String fromName, String message);
    }

    public enum Status {
        DELIVERED,
        TARGET_NOT_FOUND,
        SELECTOR_REJECTED,
        RATE_LIMITED,
        EMPTY_MESSAGE,
        NO_RECENT_CONVERSATION,
        INVALID_TARGET,
        SENDER_BANNED,
        SENDER_MUTED
    }

    public record WhisperResult(Status status, boolean deliveredMc, boolean deliveredWeb,
            boolean webOnlyNotice, String targetName, String detail) {
        public WhisperResult {
            Objects.requireNonNull(status, "status");
            targetName = targetName == null ? "" : targetName;
            detail = detail == null ? "" : detail;
        }

        public boolean delivered() {
            return status == Status.DELIVERED;
        }

        static WhisperResult error(Status status, String targetName, String detail) {
            return new WhisperResult(status, false, false, false, targetName, detail);
        }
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

    private final McPlayerDirectory directory;
    private final McWhisperDelivery mcDelivery;
    private final WebWhisperDelivery webDelivery;
    private final WebViewerRegistry webViewers;
    private final Predicate<UUID> banChecker;
    private final Predicate<UUID> muteChecker;
    private final ConcurrentHashMap<String, TokenBucket> buckets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Identity> lastInterlocutor = new ConcurrentHashMap<>();
    /** Minimum interval between idle-bucket sweeps (see {@link #cleanupIdleBuckets}). */
    private static final long CLEANUP_MIN_INTERVAL_MS = 1_000L;
    private final Object cleanupLock = new Object();
    private long lastCleanupMs;
    private boolean cleanupRan;

    public UnifiedWhisperService(McPlayerDirectory directory, McWhisperDelivery mcDelivery,
            WebWhisperDelivery webDelivery, WebViewerRegistry webViewers) {
        this(directory, mcDelivery, webDelivery, webViewers, null);
    }

    public UnifiedWhisperService(McPlayerDirectory directory, McWhisperDelivery mcDelivery,
            WebWhisperDelivery webDelivery, WebViewerRegistry webViewers, Predicate<UUID> banChecker) {
        this(directory, mcDelivery, webDelivery, webViewers, banChecker, null);
    }

    /**
     * @param muteChecker optional mute probe (e.g. the chat bridge's muted-for-chat check);
     *                    a {@code true} result rejects the send with {@link Status#SENDER_MUTED}
     *                    on every entry point (MC whisper/reply and web-origin deliveries)
     */
    public UnifiedWhisperService(McPlayerDirectory directory, McWhisperDelivery mcDelivery,
            WebWhisperDelivery webDelivery, WebViewerRegistry webViewers, Predicate<UUID> banChecker,
            Predicate<UUID> muteChecker) {
        this.directory = directory;
        this.mcDelivery = mcDelivery;
        this.webDelivery = webDelivery;
        this.webViewers = webViewers == null ? new WebViewerRegistry() : webViewers;
        this.banChecker = banChecker == null ? uuid -> false : banChecker;
        this.muteChecker = muteChecker == null ? uuid -> false : muteChecker;
    }

    public WebViewerRegistry webViewers() {
        return webViewers;
    }

    /** MC-origin whisper: {@code /w <target> <message>} (also msg/tell). */
    public WhisperResult whisper(UUID senderUuid, String senderName, String targetName,
            String rawMessage, long nowMs) {
        Identity sender = senderIdentity(senderUuid, senderName);
        return whisperInternal(sender, targetName, null, rawMessage, nowMs, true);
    }

    /** {@code /r} / {@code /reply}: reply to the most recent interlocutor (rule ④). */
    public WhisperResult reply(UUID senderUuid, String senderName, String rawMessage, long nowMs) {
        Identity sender = senderIdentity(senderUuid, senderName);
        String sanitized = sanitize(rawMessage);
        if (sanitized.isEmpty()) {
            return WhisperResult.error(Status.EMPTY_MESSAGE, "", "empty message");
        }
        if (isBanned(senderUuid)) {
            return WhisperResult.error(Status.SENDER_BANNED, "", "sender is banned");
        }
        if (senderUuid != null && isMuted(senderUuid)) {
            return WhisperResult.error(Status.SENDER_MUTED, "", "sender is muted");
        }
        if (!tryAcquire(sender, nowMs)) {
            return WhisperResult.error(Status.RATE_LIMITED, "", "rate limited");
        }
        Identity target = lastInterlocutor.get(keyOf(sender));
        if (target == null && sender.uuid() != null) {
            target = lastInterlocutor.get(keyOf(new Identity(null, sender.name())));
        }
        if (target == null) {
            return WhisperResult.error(Status.NO_RECENT_CONVERSATION, "", "no recent conversation");
        }
        return perform(sender, target, sanitized, nowMs, true);
    }

    /**
     * Web-origin whisper delivered by the gateway: the target may be given by UUID and/or name,
     * and both interlocutors' {@code /r} state is updated (rule ④ across MC/Web).
     */
    public WhisperResult deliverFromWeb(UUID senderUuid, String senderName, UUID targetUuid,
            String targetName, String rawMessage, long nowMs) {
        Identity sender = senderIdentity(senderUuid, senderName);
        String sanitized = sanitize(rawMessage);
        if (sanitized.isEmpty()) {
            return WhisperResult.error(Status.EMPTY_MESSAGE, targetName, "empty message");
        }
        if (targetName != null && isSelectorTarget(targetName)) {
            return WhisperResult.error(Status.SELECTOR_REJECTED, targetName, "selector target refused");
        }
        if (isBanned(senderUuid)) {
            return WhisperResult.error(Status.SENDER_BANNED, targetName, "sender is banned");
        }
        // Fail-closed (E-P2-08): web-origin senders must be authenticated UUIDs; a missing UUID
        // cannot be mute-checked or rate-attributed, so reject exactly like a muted sender.
        if (senderUuid == null || isMuted(senderUuid)) {
            return WhisperResult.error(Status.SENDER_MUTED, targetName, "sender is muted");
        }
        if (!tryAcquire(sender, nowMs)) {
            return WhisperResult.error(Status.RATE_LIMITED, targetName, "rate limited");
        }
        Identity target = null;
        if (targetUuid != null) {
            target = new Identity(targetUuid, targetName == null || targetName.isEmpty() ? "" : targetName);
        } else if (targetName != null && !targetName.isBlank()) {
            target = resolveByName(targetName).map(u -> new Identity(u.uuid(), u.name()))
                    .orElseGet(() -> webViewers.findByName(targetName)
                            .map(v -> new Identity(v.uuid(), v.name()))
                            .orElse(new Identity(null, targetName)));
        }
        if (target == null || (target.uuid() == null && target.name().isBlank())) {
            return WhisperResult.error(Status.INVALID_TARGET, targetName, "missing target");
        }
        return perform(sender, target, sanitized, nowMs, false);
    }

    /**
     * Web-origin {@code /r} equivalent ({@code whisper.replyFromWeb}): replies to the most
     * recent interlocutor regardless of that conversation's origin (rule ④ across MC/Web).
     * Empty-message, BAN, mute and rate-limit checks run before delivery, in the same order
     * as {@link #deliverFromWeb}; no MC echo is sent to the (web) sender.
     */
    public WhisperResult replyFromWeb(UUID senderUuid, String senderName, String rawMessage, long nowMs) {
        Identity sender = senderIdentity(senderUuid, senderName);
        String sanitized = sanitize(rawMessage);
        if (sanitized.isEmpty()) {
            return WhisperResult.error(Status.EMPTY_MESSAGE, "", "empty message");
        }
        if (isBanned(senderUuid)) {
            return WhisperResult.error(Status.SENDER_BANNED, "", "sender is banned");
        }
        // Fail-closed (E-P2-08): same authenticated-UUID rule as deliverFromWeb.
        if (senderUuid == null || isMuted(senderUuid)) {
            return WhisperResult.error(Status.SENDER_MUTED, "", "sender is muted");
        }
        if (!tryAcquire(sender, nowMs)) {
            return WhisperResult.error(Status.RATE_LIMITED, "", "rate limited");
        }
        Identity target = lastInterlocutor.get(keyOf(sender));
        if (target == null && sender.uuid() != null) {
            target = lastInterlocutor.get(keyOf(new Identity(null, sender.name())));
        }
        if (target == null) {
            return WhisperResult.error(Status.NO_RECENT_CONVERSATION, "", "no recent conversation");
        }
        return perform(sender, target, sanitized, nowMs, false);
    }

    private WhisperResult whisperInternal(Identity sender, String targetName, UUID targetUuid,
            String rawMessage, long nowMs, boolean echoToSenderMc) {
        String sanitized = sanitize(rawMessage);
        if (targetName != null && isSelectorTarget(targetName)) {
            return WhisperResult.error(Status.SELECTOR_REJECTED, targetName, "selector target refused");
        }
        if (sanitized.isEmpty()) {
            return WhisperResult.error(Status.EMPTY_MESSAGE, targetName, "empty message");
        }
        if (targetName == null || targetName.isBlank()) {
            return WhisperResult.error(Status.INVALID_TARGET, "", "missing target");
        }
        if (isBanned(sender.uuid())) {
            return WhisperResult.error(Status.SENDER_BANNED, targetName, "sender is banned");
        }
        if (sender.uuid() != null && isMuted(sender.uuid())) {
            return WhisperResult.error(Status.SENDER_MUTED, targetName, "sender is muted");
        }
        if (!tryAcquire(sender, nowMs)) {
            return WhisperResult.error(Status.RATE_LIMITED, targetName, "rate limited");
        }
        Identity target = resolveByName(targetName)
                .map(u -> new Identity(u.uuid(), u.name()))
                .orElseGet(() -> webViewers.findByName(targetName)
                        .map(v -> new Identity(v.uuid(), v.name()))
                        .orElse(new Identity(null, targetName)));
        return perform(sender, target, sanitized, nowMs, echoToSenderMc);
    }

    private WhisperResult perform(Identity sender, Identity target, String sanitized,
            long nowMs, boolean echoToSenderMc) {
        // Fresh presence resolution (a /r target may have logged off / closed the web map).
        Optional<McUser> online = target.uuid() != null
                ? directoryFindByUuid(target.uuid())
                : resolveByName(target.name());
        Optional<WebViewerRegistry.WebViewer> web = target.uuid() != null
                ? webViewers.findByUuid(target.uuid())
                : webViewers.findByName(target.name());
        if (online.isEmpty() && web.isEmpty()) {
            return WhisperResult.error(Status.TARGET_NOT_FOUND, target.name(),
                    "target is neither online nor viewing the web map");
        }
        String canonicalName = online.map(McUser::name).orElseGet(() -> web.map(WebViewerRegistry.WebViewer::name).orElse(target.name()));
        UUID targetUuid = online.map(McUser::uuid).orElseGet(() -> web.map(WebViewerRegistry.WebViewer::uuid).orElse(target.uuid()));

        boolean deliveredMc = false;
        if (online.isPresent() && mcDelivery != null) {
            mcDelivery.sendToMc(online.get().uuid(),
                    Component.text("[Whisper] " + displayName(sender) + ": " + sanitized));
            deliveredMc = true;
        }
        boolean deliveredWeb = false;
        if (web.isPresent() && webDelivery != null) {
            deliveredWeb = webDelivery.deliverToWeb(web.get().uuid(), displayName(sender), sanitized);
        }
        if (!deliveredMc && !deliveredWeb) {
            // No channel actually delivered (web port absent/refused, MC port absent):
            // never report a false DELIVERED, never echo, never touch /r state.
            return WhisperResult.error(Status.TARGET_NOT_FOUND, target.name(),
                    "target unreachable on any channel");
        }
        boolean webOnly = !deliveredMc && web.isPresent();
        Identity resolvedTarget = new Identity(targetUuid, canonicalName);
        lastInterlocutor.put(keyOf(sender), resolvedTarget);
        lastInterlocutor.put(keyOf(resolvedTarget), sender);
        if (echoToSenderMc && mcDelivery != null && sender.uuid() != null) {
            mcDelivery.sendToMc(sender.uuid(),
                    Component.text("[To " + canonicalName + "] " + sanitized));
        }
        return new WhisperResult(Status.DELIVERED, deliveredMc, deliveredWeb, webOnly,
                canonicalName, "");
    }

    // ------------------------------------------------------------ resolution helpers

    /**
     * BAN probe shared by all four entry points (MC {@code /w}·{@code /r} and web-origin
     * {@code deliverFromWeb}·{@code replyFromWeb}), always consulted before the mute probe.
     * A throwing probe (broken soft dependency, incl. {@link LinkageError}) is treated as
     * "not banned" — the same fail-open handling as {@link #isMuted}; production checkers
     * additionally marshal to the main thread with a fail-closed fallback.
     */
    private boolean isBanned(UUID senderUuid) {
        if (senderUuid == null) {
            return false;
        }
        try {
            return banChecker.test(senderUuid);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /** Mute probe; a throwing probe (absent soft dependency) is treated as "not muted". */
    private boolean isMuted(UUID senderUuid) {
        if (senderUuid == null) {
            return false;
        }
        try {
            return muteChecker.test(senderUuid);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private Optional<McUser> resolveByName(String name) {
        if (directory == null || name == null || name.isBlank()) {
            return Optional.empty();
        }
        try {
            return directory.findOnlineByName(name);
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    private Optional<McUser> directoryFindByUuid(UUID uuid) {
        if (directory == null || uuid == null) {
            return Optional.empty();
        }
        try {
            return directory.findOnlineByUuid(uuid);
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    private boolean tryAcquire(Identity sender, long nowMs) {
        if (buckets.size() >= MAX_BUCKETS) {
            cleanupIdleBuckets(nowMs);
        }
        String key = keyOf(sender);
        // Hard cap (E-P1-08): a new sender identity is fail-closed while the table is full of
        // non-idle buckets; existing buckets may still spend their tokens.
        if (!buckets.containsKey(key) && buckets.size() >= MAX_BUCKETS) {
            return false;
        }
        TokenBucket bucket = buckets.computeIfAbsent(key, k -> new TokenBucket(nowMs));
        return bucket.tryAcquire(nowMs);
    }

    /**
     * Evicts token buckets idle for over two windows (bounds memory under random-name floods).
     * Sweeps are throttled to at most once per {@link #CLEANUP_MIN_INTERVAL_MS} so a flood of
     * distinct senders at the cap cannot force a full-table scan per message.
     */
    void cleanupIdleBuckets(long nowMs) {
        synchronized (cleanupLock) {
            if (cleanupRan && nowMs - lastCleanupMs < CLEANUP_MIN_INTERVAL_MS) {
                return;
            }
            cleanupRan = true;
            lastCleanupMs = nowMs;
        }
        long cutoff = nowMs - WINDOW_MS * 2L;
        Iterator<java.util.Map.Entry<String, TokenBucket>> it = buckets.entrySet().iterator();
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

    static String keyOf(Identity identity) {
        if (identity.uuid() != null) {
            return "u:" + identity.uuid();
        }
        return "n:" + identity.name().toLowerCase(Locale.ROOT);
    }

    private static String displayName(Identity identity) {
        return identity.name() == null || identity.name().isBlank() ? "?" : identity.name();
    }

    /** Sanitizes a sender display name for both MC components and web delivery (rule ⑤). */
    static String cleanSenderName(String senderName) {
        String cleaned = sanitize(senderName);
        return cleaned.isEmpty() ? "?" : cleaned;
    }

    private static Identity senderIdentity(UUID senderUuid, String senderName) {
        return new Identity(senderUuid, cleanSenderName(senderName));
    }

    /**
     * Drops recent-conversation ({@code /r}) state for a player (quit / web leave).
     * Rate-limit buckets are deliberately NOT removed here: deleting them would let a
     * reconnect reset the limit; idle buckets are evicted by {@link #cleanupIdleBuckets}.
     * Entries belonging to the other side of a conversation with this player are removed too.
     */
    public void forgetPlayer(UUID uuid) {
        if (uuid == null) {
            return;
        }
        lastInterlocutor.remove("u:" + uuid);
        lastInterlocutor.values().removeIf(identity -> uuid.equals(identity.uuid()));
    }

    /** Most-recent interlocutor for a sender key (test/inspection helper). */
    public Optional<Identity> lastInterlocutorOf(UUID uuid, String name) {
        Identity probe = new Identity(uuid, name == null ? "" : name);
        Identity found = lastInterlocutor.get(keyOf(probe));
        if (found == null && uuid != null) {
            found = lastInterlocutor.get(keyOf(new Identity(null, probe.name())));
        }
        return Optional.ofNullable(found);
    }

    // ------------------------------------------------------------ static rules

    /**
     * True for any target-selector-shaped input: after trimming, anything starting with
     * {@code @} ({@code @a}/{@code @p}/{@code @e}/{@code @r}/{@code @s}/{@code @n}/...).
     */
    public static boolean isSelectorTarget(String target) {
        return target != null && target.trim().startsWith("@");
    }

    /**
     * Strips legacy color/format decoration ({@code §x} and {@code &x} code pairs), all remaining
     * control characters, and truncates to {@link #MAX_MESSAGE_CHARS}. A bare {@code &} that does
     * not introduce a code is kept as plain text.
     */
    public static String sanitize(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isISOControl(c)) {
                continue;
            }
            if (c == '§') {
                i++; // also drop the following code char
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

    private static boolean isLegacyCode(char c) {
        char l = Character.toLowerCase(c);
        return (l >= '0' && l <= '9') || (l >= 'a' && l <= 'f') || (l >= 'k' && l <= 'o') || l == 'r' || l == 'x';
    }

    /**
     * Completion candidates for a whisper target: MC online names ∪ web-viewing names,
     * de-duplicated case-insensitively, prefix-filtered, selectors never suggested.
     */
    public static java.util.List<String> suggestTargets(String prefix,
            Collection<String> onlineNames, Collection<String> webNames) {
        String needle = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        java.util.LinkedHashMap<String, String> byLower = new java.util.LinkedHashMap<>();
        java.util.List<String> result = new ArrayList<>();
        for (Collection<String> source : java.util.List.of(
                onlineNames == null ? java.util.List.<String>of() : onlineNames,
                webNames == null ? java.util.List.<String>of() : webNames)) {
            for (String name : source) {
                if (name == null || name.isBlank() || isSelectorTarget(name)) {
                    continue;
                }
                String lower = name.toLowerCase(Locale.ROOT);
                if (!lower.startsWith(needle) || byLower.containsKey(lower)) {
                    continue;
                }
                byLower.put(lower, name);
                result.add(name);
            }
        }
        return result;
    }
}
