package dev.fugu.jukebox.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * Manages Sync Listen (Listen Along) listener -> host bindings, multi-hop chain resolution
 * (max 4 hops with visited-set cycle guard), permission checks, and immediate host-side teardown.
 */
public final class SyncListenService {
    public static final int MAX_HOP_COUNT = 4;

    public record StartResult(
            boolean accepted,
            UUID requestedHostUuid,
            UUID effectiveHostUuid,
            PlaybackSession session,
            String errorMessage,
            long syncSeq
    ) {
        public static StartResult ok(UUID requestedHostUuid, UUID effectiveHostUuid, PlaybackSession session, long syncSeq) {
            return new StartResult(true, requestedHostUuid, effectiveHostUuid, session, "", syncSeq);
        }

        public static StartResult reject(UUID requestedHostUuid, String errorMessage) {
            return new StartResult(false, requestedHostUuid, null, null, errorMessage == null ? "" : errorMessage, 0L);
        }
    }

    public record StopResult(boolean removed, UUID previousHostUuid) {
    }

    private final Map<UUID, UUID> listenerToHost = new HashMap<>();
    private final AtomicLong syncSeqGenerator = new AtomicLong(1L);

    public synchronized StartResult startSync(
            UUID listenerUuid,
            UUID requestedHostUuid,
            Function<UUID, Boolean> isOnlineFn,
            Function<UUID, Boolean> allowSyncFn,
            Function<UUID, PlaybackSession> ownSessionFn,
            Function<UUID, PlaybackSession> audibleSessionFn
    ) {
        Objects.requireNonNull(isOnlineFn, "isOnlineFn");
        Objects.requireNonNull(allowSyncFn, "allowSyncFn");
        Objects.requireNonNull(ownSessionFn, "ownSessionFn");
        Objects.requireNonNull(audibleSessionFn, "audibleSessionFn");

        if (listenerUuid == null || requestedHostUuid == null) {
            return StartResult.reject(requestedHostUuid, "同期対象プレイヤーが見つかりません");
        }
        if (listenerUuid.equals(requestedHostUuid)) {
            return StartResult.reject(requestedHostUuid, "自分自身には同期できません");
        }
        if (!Boolean.TRUE.equals(isOnlineFn.apply(requestedHostUuid))) {
            return StartResult.reject(requestedHostUuid, "指定したプレイヤーはオフラインです");
        }
        if (!Boolean.TRUE.equals(allowSyncFn.apply(requestedHostUuid))) {
            return StartResult.reject(requestedHostUuid, "相手プレイヤーは同期聴取を許可していません");
        }

        Set<UUID> visited = new HashSet<>();
        visited.add(listenerUuid);
        visited.add(requestedHostUuid);

        UUID cur = requestedHostUuid;
        for (int hop = 0; hop <= MAX_HOP_COUNT; hop++) {
            if (!Boolean.TRUE.equals(isOnlineFn.apply(cur))) {
                return StartResult.reject(requestedHostUuid, "経由先のプレイヤーがオフラインです");
            }
            if (!Boolean.TRUE.equals(allowSyncFn.apply(cur))) {
                return StartResult.reject(requestedHostUuid, "経由先のプレイヤーは同期聴取を許可していません");
            }

            PlaybackSession own = ownSessionFn.apply(cur);
            if (own != null && own.mode() != PlaybackSession.Mode.VANILLA_DISC && own.track() != null) {
                listenerToHost.put(listenerUuid, cur);
                long seq = syncSeqGenerator.incrementAndGet();
                return StartResult.ok(requestedHostUuid, cur, own, seq);
            }

            UUID nextHop = listenerToHost.get(cur);
            if (nextHop == null) {
                PlaybackSession audible = audibleSessionFn.apply(cur);
                if (audible != null
                        && audible.mode() != PlaybackSession.Mode.VANILLA_DISC
                        && audible.track() != null
                        && audible.ownerUuid() != null
                        && !audible.ownerUuid().equals(cur)) {
                    nextHop = audible.ownerUuid();
                }
            }
            if (nextHop == null) {
                return StartResult.reject(requestedHostUuid, "相手プレイヤーは現在ジュークボックスを再生していません");
            }
            if (hop >= MAX_HOP_COUNT) {
                return StartResult.reject(requestedHostUuid, "同期の連鎖が上限（" + MAX_HOP_COUNT + "ホップ）を超えました");
            }
            if (!visited.add(nextHop)) {
                return StartResult.reject(requestedHostUuid, "同期チェーンが循環しているため接続できません");
            }
            cur = nextHop;
        }
        return StartResult.reject(requestedHostUuid, "同期対象セッションを解決できませんでした");
    }

    public synchronized StopResult stopSync(UUID listenerUuid) {
        if (listenerUuid == null) {
            return new StopResult(false, null);
        }
        UUID prev = listenerToHost.remove(listenerUuid);
        return new StopResult(prev != null, prev);
    }

    public synchronized Optional<UUID> getHost(UUID listenerUuid) {
        if (listenerUuid == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(listenerToHost.get(listenerUuid));
    }

    public synchronized boolean isSyncing(UUID listenerUuid) {
        return listenerUuid != null && listenerToHost.containsKey(listenerUuid);
    }

    public synchronized List<UUID> getListenersForHost(UUID hostUuid) {
        if (hostUuid == null) {return List.of();}
        List<UUID> result = new ArrayList<>();
        for (Map.Entry<UUID, UUID> entry : listenerToHost.entrySet()) {
            if (hostUuid.equals(entry.getValue())) {
                result.add(entry.getKey());
            }
        }
        return List.copyOf(result);
    }

    /**
     * Immediately removes all sync listeners bound to {@code hostUuid} and returns their UUIDs
     * so callers can dispatch SESSION_STOP / SYNC_STATE / TOAST notifications.
     */
    public synchronized List<UUID> clearListenersForHost(UUID hostUuid) {
        if (hostUuid == null) {
            return List.of();
        }
        List<UUID> removed = new ArrayList<>();
        var it = listenerToHost.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, UUID> entry = it.next();
            if (hostUuid.equals(entry.getValue())) {
                removed.add(entry.getKey());
                it.remove();
            }
        }
        return List.copyOf(removed);
    }

    public synchronized Map<UUID, UUID> snapshotBindings() {
        return Map.copyOf(listenerToHost);
    }

    public long nextSyncSeq() {
        return syncSeqGenerator.incrementAndGet();
    }

    public synchronized void clear() {
        listenerToHost.clear();
    }
}
