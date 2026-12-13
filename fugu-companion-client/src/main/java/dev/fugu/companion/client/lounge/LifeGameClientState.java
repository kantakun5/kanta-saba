package dev.fugu.companion.client.lounge;

import dev.fugu.companion.client.lounge.LifeGameSnapshot.NodeView;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Thread-safe singleton client state holder for the latest {@link LifeGameSnapshot}, per-revision
 * static board node cache, and monotonic version counter.
 */
public final class LifeGameClientState {
    private static final LifeGameClientState INSTANCE = new LifeGameClientState();

    private final Object lock = new Object();
    private final Map<Integer, List<NodeView>> nodesByRevision = new HashMap<>();
    private LifeGameSnapshot snapshot = LifeGameSnapshot.empty();
    private long version;

    private LifeGameClientState() {}

    public static LifeGameClientState get() {
        return INSTANCE;
    }

    public LifeGameSnapshot current() {
        synchronized (lock) {
            return snapshot;
        }
    }

    public long version() {
        synchronized (lock) {
            return version;
        }
    }

    public List<NodeView> cachedNodesForRevision(int boardRevision) {
        synchronized (lock) {
            List<NodeView> cached = nodesByRevision.get(boardRevision);
            return cached == null ? List.of() : cached;
        }
    }

    public LifeGameSnapshot onSnapshotBytes(byte[] bytes) {
        LifeGameSnapshot decoded = LifeGameProtocolCodec.decodeSnapshotS2C(bytes);
        return onSnapshot(decoded);
    }

    public LifeGameSnapshot onSnapshot(LifeGameSnapshot next) {
        LifeGameSnapshot incoming = next == null ? LifeGameSnapshot.empty() : next;
        synchronized (lock) {
            LifeGameSnapshot resolved;
            if (incoming.nodesIncluded()) {
                List<NodeView> nodesCopy = List.copyOf(incoming.nodes());
                nodesByRevision.put(incoming.boardRevision(), nodesCopy);
                resolved = incoming;
            } else {
                List<NodeView> cached = nodesByRevision.get(incoming.boardRevision());
                resolved = cached != null ? incoming.withNodes(cached) : incoming;
            }
            snapshot = resolved;
            version++;
            return resolved;
        }
    }

    /** Clears snapshot state and board node cache on client disconnect or world change. */
    public void clear() {
        synchronized (lock) {
            snapshot = LifeGameSnapshot.empty();
            nodesByRevision.clear();
            version++;
        }
    }

    /**
     * Returns {@code true} only when {@code lastEventKind} explicitly signals {@code "OPEN"},
     * preventing background state updates from reopening a dismissed screen.
     */
    public static boolean shouldAutoOpenLifeGame(String lastEventKind) {
        return lastEventKind != null && "OPEN".equalsIgnoreCase(lastEventKind.trim());
    }
}
