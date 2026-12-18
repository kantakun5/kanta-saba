package dev.fugu.companion.client.tab;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Client-side gate for the short command response. This is the logic behind {@code
 * ClientReceiveMessageEvents.ALLOW_GAME}; the event listener only forwards {@link
 * #onGameMessage(String, boolean, long)}'s result.
 *
 * <p>Only lines tied to a nonce this client issued are cancelled, so normal chat, other mods' lines
 * and server broadcasts are untouched. Staleness is decided by one-shot nonces plus a request TTL,
 * not by comparing the server clock to the client clock. A superseded, duplicated or expired nonce
 * is cancelled but never applied.
 */
public final class TabResponseInbox {
    public static final long RATE_MS = 250L;
    public static final long REQUEST_TTL_MS = 8_000L;
    public static final long CACHE_MS = 3_000L;
    public static final long RECENT_MS = 30_000L;
    public static final int RECENT_MAX = 64;

    public enum Outcome {
        APPLIED,
        IGNORED_NOT_OURS,
        IGNORED_OURS,
        REJECTED
    }

    /** What this client expects from a nonce. A trade answer never applies to a detail request. */
    private enum Expect {
        UUID,
        NAME
    }

    public record Result(
            Outcome outcome,
            TabWireParse.Kind kind,
            TabWireParse.Reject reject,
            boolean cancel,
            TabDetail detail,
            String result,
            String message) {

        public boolean applied() {
            return outcome == Outcome.APPLIED;
        }

        static Result notOurs(TabWireParse.Reject reject) {
            return new Result(
                    Outcome.IGNORED_NOT_OURS, TabWireParse.Kind.NONE, reject, false, null, null, null);
        }

        static Result ignored(TabWireParse.Reject reject) {
            return new Result(
                    Outcome.IGNORED_OURS, TabWireParse.Kind.NONE, reject, true, null, null, null);
        }

        static Result rejected(TabWireParse.Kind kind, TabWireParse.Reject reject) {
            return new Result(Outcome.REJECTED, kind, reject, true, null, null, null);
        }

        static Result appliedDetail(TabDetail detail) {
            return new Result(
                    Outcome.APPLIED, TabWireParse.Kind.DETAIL, null, true, detail, null, null);
        }

        static Result appliedTrade(String result, String message) {
            return new Result(
                    Outcome.APPLIED,
                    TabWireParse.Kind.TRADE,
                    null,
                    true,
                    null,
                    result,
                    message);
        }

        static Result appliedPay(String result, String message) {
            return new Result(
                    Outcome.APPLIED,
                    TabWireParse.Kind.PAY,
                    null,
                    true,
                    null,
                    result,
                    message);
        }

        static Result appliedError(String code, String message) {
            return new Result(
                    Outcome.APPLIED,
                    TabWireParse.Kind.ERROR,
                    null,
                    true,
                    null,
                    code,
                    message);
        }
    }

    private record Pending(
            String nonce,
            TabWireParse.Kind kind,
            UUID target,
            String expectedName,
            Expect expect,
            long issuedAt) {}

    private record Cached(TabDetail detail, long storedAt) {}

    private final SecureRandom random;
    private final Map<String, Pending> pending = new HashMap<>();
    private final Map<String, Long> recent = new HashMap<>();
    private Cached cached;
    private UUID focus;
    private boolean sessionActive = true;
    private long lastSentAt = Long.MIN_VALUE / 4;
    private int issued;
    private int applied;
    private int cancelled;

    public TabResponseInbox(SecureRandom random) {
        this.random = random;
    }

    public TabResponseInbox() {
        this(new SecureRandom());
    }

    public void sessionStart() {
        sessionActive = true;
        pending.clear();
        recent.clear();
        cached = null;
        focus = null;
        lastSentAt = Long.MIN_VALUE / 4;
    }

    /** Disconnect: nothing from this session may be applied or stay visible-relevant. */
    public void logout(long now) {
        sessionActive = false;
        moveAllPendingToRecent(now);
        pending.clear();
        cached = null;
        focus = null;
    }

    /** Screen closed / Esc / Alt release: pending requests are cancelled, cache is dropped. */
    public void closeScreen(long now) {
        moveAllPendingToRecent(now);
        pending.clear();
        cached = null;
        focus = null;
    }

    /** Hover/pin changed. Pending answers for other targets are cancelled, and the cache dropped. */
    public void focus(UUID target, long now) {
        if (!java.util.Objects.equals(focus, target)) {
            Iterator<Map.Entry<String, Pending>> it = pending.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Pending> entry = it.next();
                UUID pendingTarget = entry.getValue().target();
                if (pendingTarget == null || !pendingTarget.equals(target)) {
                    remember(entry.getKey(), now);
                    it.remove();
                }
            }
            if (cached != null && !cached.detail().playerId().equals(target)) {
                cached = null;
            }
        }
        focus = target;
    }

    /** Drops any outstanding request (e.g. switching from a hover target to a name lookup). */
    public void cancelPending(long now) {
        moveAllPendingToRecent(now);
        pending.clear();
    }

    /** Issues at most one nonce per 250 ms. Returns the nonce that was actually sent. */
    public Optional<String> requestDetail(UUID target, String expectedName, long now) {
        if (!sessionActive || target == null) {
            return Optional.empty();
        }
        return issue(TabWireParse.Kind.DETAIL, target, expectedName, Expect.UUID, now);
    }

    /**
     * Offline lookup through the server directory ({@code /fugu tab detail <name>}). The target is
     * unknown until the answer arrives, so the name is the only correlation besides the nonce.
     */
    public Optional<String> requestDetailByName(String query, long now) {
        if (!sessionActive || query == null || query.isBlank()) {
            return Optional.empty();
        }
        return issue(TabWireParse.Kind.DETAIL, null, query.strip(), Expect.NAME, now);
    }

    public Optional<String> requestTrade(UUID target, String expectedName, long now) {
        if (!sessionActive || target == null) {
            return Optional.empty();
        }
        return issue(TabWireParse.Kind.TRADE, target, expectedName, Expect.UUID, now);
    }

    public Optional<String> requestPay(UUID target, String expectedName, long now) {
        if (!sessionActive || target == null) {
            return Optional.empty();
        }
        return issue(TabWireParse.Kind.PAY, target, expectedName, Expect.UUID, now);
    }

    private Optional<String> issue(
            TabWireParse.Kind kind, UUID target, String expectedName, Expect expect, long now) {
        if (now - lastSentAt < RATE_MS) {
            return Optional.empty();
        }
        Iterator<Map.Entry<String, Pending>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Pending> entry = it.next();
            remember(entry.getKey(), now);
            it.remove();
        }
        String nonce = newNonce();
        pending.put(nonce, new Pending(nonce, kind, target, expectedName, expect, now));
        recent.remove(nonce);
        lastSentAt = now;
        issued++;
        return Optional.of(nonce);
    }

    /** Entrypoint for the dedicated {@code fugu:tab_s2c} channel. */
    public Result onPacket(String line, long now) {
        return onGameMessage(line, false, now);
    }

    /**
     * @param now client monotonic-ish time in ms
     * @return the value the ALLOW_GAME listener must return; false hides the line
     */
    public Result onGameMessage(String line, boolean overlay, long now) {
        if (overlay || line == null || !line.startsWith("FGT1|")) {
            return Result.notOurs(null);
        }
        pruneRecent(now);
        String nonce = TabWireParse.nonceOf(line);
        boolean ours = nonce != null && (pending.containsKey(nonce) || recent.containsKey(nonce));
        TabWireParse.Parsed parsed = TabWireParse.parse(line);
        if (!parsed.ok()) {
            if (ours) {
                pending.remove(nonce);
                remember(nonce, now);
                cancelled++;
                return Result.rejected(parsed.kind(), parsed.reject());
            }
            return Result.notOurs(parsed.reject());
        }
        if (!ours) {
            return Result.notOurs(null);
        }
        Pending request = pending.remove(nonce);
        if (request == null) {
            cancelled++;
            return Result.ignored(TabWireParse.Reject.NOT_OUTSTANDING);
        }
        remember(nonce, now);
        if (now - request.issuedAt() > REQUEST_TTL_MS) {
            cancelled++;
            return Result.rejected(parsed.kind(), TabWireParse.Reject.EXPIRED);
        }
        // An error envelope is valid for either a detail or a trade request; it is the server's
        // failure answer and must reach the UI so it does not wait for the 8 s timeout.
        if (parsed.kind() == TabWireParse.Kind.ERROR) {
            applied++;
            return Result.appliedError(parsed.result(), parsed.message());
        }
        if (request.kind() != parsed.kind()) {
            cancelled++;
            return Result.rejected(parsed.kind(), TabWireParse.Reject.BAD_KIND);
        }
        if (parsed.kind() == TabWireParse.Kind.TRADE) {
            applied++;
            return Result.appliedTrade(parsed.result(), parsed.message());
        }
        if (parsed.kind() == TabWireParse.Kind.PAY) {
            applied++;
            return Result.appliedPay(parsed.result(), parsed.message());
        }
        TabDetail detail = parsed.detail();
        if (request.target() != null && !detail.playerId().equals(request.target())) {
            cached = null;
            cancelled++;
            return Result.rejected(parsed.kind(), TabWireParse.Reject.TARGET_MISMATCH);
        }
        String expectedName = request.expectedName();
        if (expectedName != null && !expectedName.isEmpty()) {
            boolean matches =
                    request.expect() == Expect.NAME
                            ? detail.name().equalsIgnoreCase(expectedName)
                                    || detail.name()
                                            .toLowerCase(java.util.Locale.ROOT)
                                            .startsWith(
                                                    expectedName.toLowerCase(java.util.Locale.ROOT))
                                    || detail.playerId().toString().equalsIgnoreCase(expectedName)
                            : expectedName.equals(detail.name());
            if (!matches) {
                cached = null;
                focus = null;
                cancelled++;
                return Result.rejected(parsed.kind(), TabWireParse.Reject.NAME_CHANGED);
            }
        }
        cached = new Cached(detail, now);
        applied++;
        return Result.appliedDetail(detail);
    }

    public Optional<TabDetail> cached(UUID target, long now) {
        if (cached == null || target == null) {
            return Optional.empty();
        }
        if (!cached.detail().playerId().equals(target)) {
            return Optional.empty();
        }
        if (now - cached.storedAt() > CACHE_MS) {
            cached = null;
            return Optional.empty();
        }
        return Optional.of(cached.detail());
    }

    public boolean hasPending(UUID target, long now) {
        pruneExpiredPending(now);
        if (target == null) {
            return false;
        }
        for (Pending request : pending.values()) {
            if (target.equals(request.target())) {
                return true;
            }
        }
        return false;
    }

    /** True while a request is still worth waiting for. Expired entries are retired. */
    public boolean hasPending(long now) {
        pruneExpiredPending(now);
        return !pending.isEmpty();
    }

    private void pruneExpiredPending(long now) {
        Iterator<Map.Entry<String, Pending>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Pending> entry = it.next();
            if (now - entry.getValue().issuedAt() > REQUEST_TTL_MS) {
                remember(entry.getKey(), now);
                it.remove();
            }
        }
    }

    public int openRequests() {
        return pending.size();
    }

    public int issuedCount() {
        return issued;
    }

    public int appliedCount() {
        return applied;
    }

    public int cancelledCount() {
        return cancelled;
    }

    /** Counts only; never the payload, the values, or a raw line. */
    public String describe() {
        return "inbox(open="
                + pending.size()
                + ", issued="
                + issued
                + ", applied="
                + applied
                + ", cancelled="
                + cancelled
                + ")";
    }

    private void moveAllPendingToRecent(long now) {
        for (String nonce : pending.keySet()) {
            remember(nonce, now);
        }
    }

    private void remember(String nonce, long now) {
        recent.put(nonce, now + RECENT_MS);
        if (recent.size() > RECENT_MAX) {
            String oldest = null;
            long oldestAt = Long.MAX_VALUE;
            for (Map.Entry<String, Long> entry : recent.entrySet()) {
                if (entry.getValue() < oldestAt) {
                    oldestAt = entry.getValue();
                    oldest = entry.getKey();
                }
            }
            if (oldest != null) {
                recent.remove(oldest);
            }
        }
    }

    private void pruneRecent(long now) {
        recent.entrySet().removeIf(entry -> entry.getValue() <= now);
    }

    private String newNonce() {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-";
        StringBuilder out = new StringBuilder(12);
        for (int i = 0; i < 12; i++) {
            out.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return out.toString();
    }
}
