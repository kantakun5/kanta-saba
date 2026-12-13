package dev.fugu.map.gateway.http;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Single authenticated RFC 6455 WebSocket connection with a bounded async send queue,
 * bounded FM3D mesh queue, coalescing latest-FMA2 slot, non-deadlocking close,
 * chunk subscription state + rate limiter, and POV / Jukebox state.
 */
public final class WebSocketConnection {
    public static final int MAX_NORMAL_QUEUE_SIZE = 64;
    public static final int MAX_MESH_QUEUE_SIZE = 32;
    private static final int MAX_KNOWN_JUKEBOX_SESSIONS = 128;
    private static final long CLOSE_WAIT_TIMEOUT_MS = 150L;

    private record QueuedMesh(long generation, byte[] frame) {
    }

    private final String connectionId;
    private final String sessionId;
    private final UUID mcUuid;
    private final String mcName;
    private final String discordUserId;
    private final Socket socket;
    private final OutputStream out;

    private final Object queueLock = new Object();
    private final Deque<byte[]> normalQueue = new ArrayDeque<>(MAX_NORMAL_QUEUE_SIZE);
    private final Deque<QueuedMesh> meshQueue = new ArrayDeque<>(MAX_MESH_QUEUE_SIZE);
    private byte[] pendingFma2Frame;
    private byte[] pendingCloseFrame;
    private boolean closeFrameQueued;
    private final CountDownLatch writerDoneLatch = new CountDownLatch(1);

    private final Object stateLock = new Object();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private volatile long lastVerifiedMs;
    private volatile long subscriptionGen;
    private String subscribedWorld;
    private int centerCx;
    private int centerCz;
    private int radius;
    private final Deque<Long> subscribeTimestampsMs = new ArrayDeque<>();

    private UUID povTargetUuid;
    private String povMode;
    private String listeningJukeboxSessionId;
    private final LinkedHashSet<String> knownJukeboxSessionIds = new LinkedHashSet<>();

    public WebSocketConnection(
            String sessionId,
            UUID mcUuid,
            String mcName,
            String discordUserId,
            long lastVerifiedMs,
            Socket socket,
            OutputStream out) {
        this.connectionId = UUID.randomUUID().toString();
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.mcUuid = Objects.requireNonNull(mcUuid, "mcUuid");
        this.mcName = Objects.requireNonNull(mcName, "mcName");
        this.discordUserId = Objects.requireNonNull(discordUserId, "discordUserId");
        this.lastVerifiedMs = lastVerifiedMs;
        this.socket = Objects.requireNonNull(socket, "socket");
        this.out = Objects.requireNonNull(out, "out");
        Thread.ofVirtual().name("fugu-ws-writer-" + this.connectionId).start(this::writerLoop);
    }

    public String connectionId() {
        return connectionId;
    }

    public String sessionId() {
        return sessionId;
    }

    public UUID mcUuid() {
        return mcUuid;
    }

    public String mcName() {
        return mcName;
    }

    public String discordUserId() {
        return discordUserId;
    }

    public long lastVerifiedMs() {
        return lastVerifiedMs;
    }

    public void setLastVerifiedMs(long lastVerifiedMs) {
        this.lastVerifiedMs = lastVerifiedMs;
    }

    public boolean isClosed() {
        return closed.get() || socket.isClosed();
    }

    public boolean tryAcquireSubscribeRate(long nowMs, int maxPerSec) {
        int limit = Math.max(1, maxPerSec);
        synchronized (stateLock) {
            long cutoff = nowMs - 1_000L;
            while (!subscribeTimestampsMs.isEmpty() && subscribeTimestampsMs.peekFirst() <= cutoff) {
                subscribeTimestampsMs.removeFirst();
            }
            if (subscribeTimestampsMs.size() >= limit) {
                return false;
            }
            subscribeTimestampsMs.addLast(nowMs);
            return true;
        }
    }

    public long setSubscription(String world, int cx, int cz, int radius) {
        boolean worldChanged;
        long gen;
        synchronized (stateLock) {
            worldChanged = !Objects.equals(this.subscribedWorld, world);
            this.subscribedWorld = world;
            this.centerCx = cx;
            this.centerCz = cz;
            this.radius = radius;
            gen = this.subscriptionGen + 1L;
            this.subscriptionGen = gen;
        }
        synchronized (queueLock) {
            if (worldChanged) {
                pendingFma2Frame = null;
            }
            meshQueue.clear();
            queueLock.notifyAll();
        }
        return gen;
    }

    public long subscriptionGeneration() {
        return subscriptionGen;
    }

    public String subscribedWorld() {
        synchronized (stateLock) {
            return subscribedWorld;
        }
    }

    public long subscriptionGenIfSubscribed(String world, int cx, int cz) {
        if (world == null) {
            return -1L;
        }
        synchronized (stateLock) {
            if (subscribedWorld == null || radius <= 0 || !subscribedWorld.equals(world)) {
                return -1L;
            }
            long dx = Math.abs((long) cx - (long) centerCx);
            long dz = Math.abs((long) cz - (long) centerCz);
            if (dx <= radius && dz <= radius) {
                return subscriptionGen;
            }
            return -1L;
        }
    }

    public boolean isSubscribedTo(String world, int cx, int cz) {
        return subscriptionGenIfSubscribed(world, cx, cz) >= 0L;
    }

    public void setPov(UUID targetUuid, String mode) {
        synchronized (stateLock) {
            this.povTargetUuid = targetUuid;
            this.povMode = mode;
        }
    }

    public void clearPov() {
        synchronized (stateLock) {
            this.povTargetUuid = null;
            this.povMode = null;
        }
    }

    public UUID povTargetUuid() {
        synchronized (stateLock) {
            return povTargetUuid;
        }
    }

    public String povMode() {
        synchronized (stateLock) {
            return povMode;
        }
    }

    public void setListeningJukeboxSessionId(String sessionId) {
        synchronized (stateLock) {
            this.listeningJukeboxSessionId = sessionId;
        }
    }

    public String listeningJukeboxSessionId() {
        synchronized (stateLock) {
            return listeningJukeboxSessionId;
        }
    }

    public void replaceKnownJukeboxSessionIds(Collection<String> ids) {
        synchronized (stateLock) {
            knownJukeboxSessionIds.clear();
            if (ids != null) {
                for (String id : ids) {
                    markJukeboxSessionVisibleLocked(id);
                }
            }
        }
    }

    public void markJukeboxSessionVisible(String id) {
        if (id == null || id.isBlank()) {
            return;
        }
        synchronized (stateLock) {
            markJukeboxSessionVisibleLocked(id);
        }
    }

    public boolean consumeRevocableJukeboxSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }
        synchronized (stateLock) {
            boolean wasListening = sessionId.equals(listeningJukeboxSessionId);
            if (wasListening) {
                listeningJukeboxSessionId = null;
            }
            boolean wasKnown = knownJukeboxSessionIds.remove(sessionId);
            return wasListening || wasKnown;
        }
    }

    private void markJukeboxSessionVisibleLocked(String id) {
        if (id == null || id.isBlank()) {
            return;
        }
        knownJukeboxSessionIds.remove(id);
        while (knownJukeboxSessionIds.size() >= MAX_KNOWN_JUKEBOX_SESSIONS) {
            Iterator<String> it = knownJukeboxSessionIds.iterator();
            if (!it.hasNext()) {
                break;
            }
            it.next();
            it.remove();
        }
        knownJukeboxSessionIds.add(id);
    }

    public boolean sendText(String json) {
        if (json == null || isClosed()) {
            return false;
        }
        byte[] frame;
        try {
            frame = WebSocketFrame.encodeServerText(json);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        return enqueueNormal(frame);
    }

    public boolean sendBinary(byte[] payload) {
        if (payload == null || isClosed()) {
            return false;
        }
        byte[] frame;
        try {
            frame = WebSocketFrame.encodeServerBinary(payload);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        return enqueueNormal(frame);
    }

    public boolean sendBinaryFma2(byte[] payload) {
        if (payload == null || isClosed()) {
            return false;
        }
        byte[] frame;
        try {
            frame = WebSocketFrame.encodeServerBinary(payload);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        synchronized (queueLock) {
            if (closed.get() || socket.isClosed()) {
                return false;
            }
            pendingFma2Frame = frame;
            queueLock.notifyAll();
            return true;
        }
    }

    public boolean sendBinaryMeshBackfill(byte[] payload, long expectedGen, long waitTimeoutMs) {
        if (payload == null || isClosed() || subscriptionGen != expectedGen) {
            return false;
        }
        byte[] frame;
        try {
            frame = WebSocketFrame.encodeServerBinary(payload);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        long boundedWaitMs = Math.max(0L, waitTimeoutMs);
        long deadlineNs = System.nanoTime() + boundedWaitMs * 1_000_000L;
        synchronized (queueLock) {
            while (meshQueue.size() >= MAX_MESH_QUEUE_SIZE) {
                if (closed.get() || socket.isClosed() || subscriptionGen != expectedGen) {
                    return false;
                }
                long remainingNs = deadlineNs - System.nanoTime();
                if (remainingNs <= 0L) {
                    return false;
                }
                long waitMs = Math.max(1L, remainingNs / 1_000_000L);
                try {
                    queueLock.wait(waitMs);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            if (closed.get() || socket.isClosed() || subscriptionGen != expectedGen) {
                return false;
            }
            meshQueue.addLast(new QueuedMesh(expectedGen, frame));
            queueLock.notifyAll();
            return true;
        }
    }

    public boolean sendBinaryMeshDelta(byte[] payload, long expectedGen) {
        if (payload == null || expectedGen < 0L || isClosed() || subscriptionGen != expectedGen) {
            return false;
        }
        byte[] frame;
        try {
            frame = WebSocketFrame.encodeServerBinary(payload);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        synchronized (queueLock) {
            if (closed.get() || socket.isClosed()
                    || subscriptionGen != expectedGen
                    || meshQueue.size() >= MAX_MESH_QUEUE_SIZE) {
                return false;
            }
            meshQueue.addLast(new QueuedMesh(expectedGen, frame));
            queueLock.notifyAll();
            return true;
        }
    }

    public boolean sendPong(byte[] payload) {
        if (isClosed()) {
            return false;
        }
        byte[] frame;
        try {
            frame = WebSocketFrame.encodeServerPong(payload);
        } catch (IllegalArgumentException ex) {
            return false;
        }
        return enqueueNormal(frame);
    }

    public void close(int code, String reason) {
        if (initiateClose(code, reason)) {
            finishClose(CLOSE_WAIT_TIMEOUT_MS);
        }
    }

    boolean initiateClose(int code, String reason) {
        if (closed.get()) {
            return false;
        }
        byte[] closeFrame = null;
        try {
            closeFrame = WebSocketFrame.encodeServerClose(code, reason);
        } catch (IllegalArgumentException ignored) {
            // best effort
        }
        synchronized (queueLock) {
            if (!closed.compareAndSet(false, true)) {
                return false;
            }
            normalQueue.clear();
            meshQueue.clear();
            pendingFma2Frame = null;
            pendingCloseFrame = closeFrame;
            closeFrameQueued = (closeFrame != null);
            queueLock.notifyAll();
        }
        return true;
    }

    void finishClose(long waitTimeoutMs) {
        boolean interrupted = false;
        try {
            if (waitTimeoutMs > 0L) {
                writerDoneLatch.await(waitTimeoutMs, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException ex) {
            interrupted = true;
        } finally {
            closeSocketQuietly();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public void closeQuietly() {
        boolean waitForPendingClose = false;
        synchronized (queueLock) {
            if (closeFrameQueued && writerDoneLatch.getCount() > 0L) {
                waitForPendingClose = true;
            } else {
                closed.set(true);
                normalQueue.clear();
                meshQueue.clear();
                pendingFma2Frame = null;
                pendingCloseFrame = null;
                queueLock.notifyAll();
            }
        }
        if (waitForPendingClose) {
            finishClose(CLOSE_WAIT_TIMEOUT_MS);
        } else {
            closeSocketQuietly();
        }
    }

    private boolean enqueueNormal(byte[] frame) {
        if (closed.get() || socket.isClosed()) {
            return false;
        }
        boolean overflow = false;
        synchronized (queueLock) {
            if (closed.get() || socket.isClosed()) {
                return false;
            }
            if (normalQueue.size() >= MAX_NORMAL_QUEUE_SIZE) {
                overflow = true;
                closed.set(true);
                normalQueue.clear();
                meshQueue.clear();
                pendingFma2Frame = null;
                pendingCloseFrame = null;
                closeFrameQueued = false;
                queueLock.notifyAll();
            } else {
                normalQueue.addLast(frame);
                queueLock.notifyAll();
                return true;
            }
        }
        if (overflow) {
            closeSocketQuietly();
        }
        return false;
    }

    private void writerLoop() {
        try {
            while (true) {
                byte[] next;
                boolean isClose = false;
                synchronized (queueLock) {
                    while (normalQueue.isEmpty()
                            && pendingFma2Frame == null
                            && meshQueue.isEmpty()
                            && pendingCloseFrame == null
                            && !closed.get()) {
                        try {
                            queueLock.wait();
                        } catch (InterruptedException ignored) {
                            // Re-evaluate closed state.
                        }
                    }
                    if (pendingCloseFrame != null) {
                        next = pendingCloseFrame;
                        pendingCloseFrame = null;
                        isClose = true;
                    } else if (closed.get()) {
                        break;
                    } else if (!normalQueue.isEmpty()) {
                        next = normalQueue.removeFirst();
                    } else if (pendingFma2Frame != null) {
                        next = pendingFma2Frame;
                        pendingFma2Frame = null;
                    } else if (!meshQueue.isEmpty()) {
                        QueuedMesh item = meshQueue.removeFirst();
                        queueLock.notifyAll();
                        if (item.generation() != subscriptionGen) {
                            continue;
                        }
                        next = item.frame();
                    } else {
                        continue;
                    }
                }
                if (socket.isClosed()) {
                    break;
                }
                out.write(next);
                out.flush();
                if (isClose) {
                    break;
                }
            }
        } catch (IOException ignored) {
            // Socket closed or broken pipe.
        } finally {
            closed.set(true);
            synchronized (queueLock) {
                normalQueue.clear();
                meshQueue.clear();
                pendingFma2Frame = null;
                pendingCloseFrame = null;
                queueLock.notifyAll();
            }
            closeSocketQuietly();
            writerDoneLatch.countDown();
        }
    }

    private void closeSocketQuietly() {
        if (!socket.isClosed()) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // best effort
            }
        }
    }
}
