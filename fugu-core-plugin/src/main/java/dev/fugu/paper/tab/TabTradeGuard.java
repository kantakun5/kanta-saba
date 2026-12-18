package dev.fugu.paper.tab;

import dev.fugu.api.tab.TabWireFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Server-side guard for {@code /fugu tab trade <uuid> <nonce>} (B-135-A).
 *
 * <p>The Companion already sends one request per click, but the server must not trust that: a nonce
 * is accepted once, attempts are rate limited, and the target/self/online/plugin/permission checks
 * happen before the existing {@code /trade} command is dispatched. This class has no Bukkit types so
 * the decisions are unit tested; {@link TabCommand} supplies the live values.
 */
public final class TabTradeGuard {
    public static final long RATE_MS = 250L;
    public static final long NONCE_TTL_MS = 30_000L;
    /** After a dispatch, the same viewer+target is not dispatched again inside this window. */
    public static final long DISPATCH_WINDOW_MS = 1_200L;
    public static final int MAX_NONCES = 256;

    public record Decision(boolean allowed, String code, String message) {
        static Decision reject(String code, String message) {
            return new Decision(false, code, message);
        }

        static Decision ok() {
            return new Decision(true, "OK", "取引を開始しました。相手の画面も開きます");
        }
    }

    private final Map<UUID, Long> lastAttempt = new LinkedHashMap<>();
    private final Map<String, Long> usedNonces = new LinkedHashMap<>();
    private final Map<String, Long> lastDispatch = new LinkedHashMap<>();

    public Decision check(
            UUID viewerId,
            UUID targetId,
            boolean online,
            boolean pluginEnabled,
            boolean permission,
            String nonce,
            long now) {
        return check(viewerId, targetId, online, pluginEnabled, permission, nonce, now, false);
    }

    /**
     * As {@link #check(UUID, UUID, boolean, boolean, boolean, String, long)} plus the snapshot
     * concealment fact: a concealed (vanish/spectator) target that this viewer may not see is
     * rejected exactly like an offline target, so the trade bridge cannot be used as a presence
     * oracle for hidden players.
     *
     * @param targetConcealedFromViewer true when the target row is concealed and the viewer lacks
     *     see-vanished privilege (self-view is exempted by the SELF check)
     */
    public Decision check(
            UUID viewerId,
            UUID targetId,
            boolean online,
            boolean pluginEnabled,
            boolean permission,
            String nonce,
            long now,
            boolean targetConcealedFromViewer) {
        purge(now);
        if (viewerId == null || targetId == null) {
            return Decision.reject("BAD_TARGET", "取引の対象が不正です");
        }
        if (!TabWireFormat.isValidNonce(nonce)) {
            return Decision.reject("BAD_NONCE", "取引のリクエストが不正です");
        }
        String key = viewerId + ":" + nonce;
        Long usedUntil = usedNonces.get(key);
        if (usedUntil != null && usedUntil > now) {
            return Decision.reject("REPLAY", "同じ操作がすでに処理されています");
        }
        Long last = lastAttempt.get(viewerId);
        if (last != null && now - last >= 0L && now - last < RATE_MS) {
            return Decision.reject("RATE_LIMITED", "少し待ってからもう一度お試しください");
        }
        // A different nonce inside the dispatch window is the double-click that R3 observed: the
        // session is already being opened, so the server must not run `/trade` twice.
        Long dispatched = lastDispatch.get(viewerId + ":" + targetId);
        if (dispatched != null && now - dispatched >= 0L && now - dispatched < DISPATCH_WINDOW_MS) {
            return Decision.reject("IN_FLIGHT", "取引を開始しています（二重送信を防ぎました）");
        }
        lastAttempt.put(viewerId, now);
        if (viewerId.equals(targetId)) {
            return Decision.reject("SELF", "自分とは取引できません");
        }
        if (targetConcealedFromViewer) {
            return Decision.reject(
                    "OFFLINE", "相手がオンラインではありません（オフラインへは取引を開きません）");
        }
        if (!online) {
            return Decision.reject(
                    "OFFLINE", "相手がオンラインではありません（オフラインへは取引を開きません）");
        }
        if (!pluginEnabled) {
            return Decision.reject("PLUGIN_UNAVAILABLE", "取引機能が利用できません");
        }
        if (!permission) {
            return Decision.reject("NO_PERMISSION", "取引の権限がありません（fugu.trade.use）");
        }
        usedNonces.put(key, now + NONCE_TTL_MS);
        lastDispatch.put(viewerId + ":" + targetId, now);
        return Decision.ok();
    }

    public int usedNonceCount() {
        return usedNonces.size();
    }

    private void purge(long now) {
        Iterator<Map.Entry<UUID, Long>> attempts = lastAttempt.entrySet().iterator();
        while (attempts.hasNext()) {
            Map.Entry<UUID, Long> entry = attempts.next();
            if (now - entry.getValue() > NONCE_TTL_MS) {
                attempts.remove();
            }
        }
        Iterator<Map.Entry<String, Long>> it = usedNonces.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> entry = it.next();
            if (entry.getValue() <= now) {
                it.remove();
            }
        }
        Iterator<Map.Entry<String, Long>> dispatch = lastDispatch.entrySet().iterator();
        while (dispatch.hasNext()) {
            Map.Entry<String, Long> entry = dispatch.next();
            if (now - entry.getValue() > NONCE_TTL_MS) {
                dispatch.remove();
            }
        }
        while (usedNonces.size() > MAX_NONCES) {
            Iterator<String> oldest = usedNonces.keySet().iterator();
            if (!oldest.hasNext()) {
                break;
            }
            oldest.next();
            oldest.remove();
        }
    }
}
