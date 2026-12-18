package dev.fugu.companion.client.market;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import dev.fugu.companion.client.market.MarketSnapshot.BoardCatalogRow;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Thread-safe client state holder for the market terminal snapshot and active NEWS toast queue. */
public final class MarketClientState {
    public static final int MAX_VISIBLE_TOASTS = 3;
    public static final int MAX_SEEN_TOAST_IDS = 64;
    public static final long TOAST_DURATION_MS = 6_000L;
    public static final long TOAST_SLIDE_IN_MS = 240L;
    public static final long TOAST_FADE_OUT_MS = 360L;

    private static final MarketClientState INSTANCE = new MarketClientState();

    public record ActiveToast(MarketToast toast, long receivedAtMs, float slideProgress, float alpha) {}

    private record ToastSlot(MarketToast toast, long receivedAtMs) {}

    private final AtomicReference<MarketSnapshot> snapshot = new AtomicReference<>(MarketSnapshot.EMPTY);
    private final AtomicLong revision = new AtomicLong(0L);
    private final Deque<ToastSlot> toastQueue = new ArrayDeque<>();
    private final LinkedHashSet<Long> seenToastIds = new LinkedHashSet<>();

    public MarketClientState() {}

    public static MarketClientState get() {
        return INSTANCE;
    }

    public MarketSnapshot snapshot() {
        return snapshot.get();
    }

    public boolean hasSnapshot() {
        return revision.get() > 0L;
    }

    public long revision() {
        return revision.get();
    }

    public MarketSnapshot onSnapshotBytes(byte[] payload) {
        MarketSnapshot decoded = MarketProtocolCodec.decodeSnapshotS2C(payload);
        snapshot.set(decoded);
        revision.incrementAndGet();
        return decoded;
    }

    public MarketToast onToastBytes(byte[] payload, long nowMs) {
        MarketToast decoded = MarketProtocolCodec.decodeToastS2C(payload);
        pushToast(decoded, nowMs);
        return decoded;
    }

    public void pushToast(MarketToast toast, long nowMs) {
        if (toast == null || toast.headline().isBlank()) {
            return;
        }
        synchronized (toastQueue) {
            pruneExpiredLocked(nowMs);
            if (toast.id() > 0L) {
                if (seenToastIds.contains(toast.id())) {
                    return;
                }
                seenToastIds.add(toast.id());
                while (seenToastIds.size() > MAX_SEEN_TOAST_IDS) {
                    Iterator<Long> oldest = seenToastIds.iterator();
                    if (oldest.hasNext()) {
                        oldest.next();
                        oldest.remove();
                    } else {
                        break;
                    }
                }
            }
            toastQueue.addFirst(new ToastSlot(toast, nowMs));
            while (toastQueue.size() > MAX_VISIBLE_TOASTS) {
                toastQueue.removeLast();
            }
        }
    }

    public List<ActiveToast> activeToasts(long nowMs) {
        synchronized (toastQueue) {
            pruneExpiredLocked(nowMs);
            if (toastQueue.isEmpty()) {
                return List.of();
            }
            List<ActiveToast> out = new ArrayList<>(toastQueue.size());
            for (ToastSlot slot : toastQueue) {
                long elapsed = Math.max(0L, nowMs - slot.receivedAtMs());
                float slide = Math.min(1.0f, elapsed / (float) TOAST_SLIDE_IN_MS);
                // Ease-out cubic
                float inv = 1.0f - slide;
                float easedSlide = 1.0f - inv * inv * inv;
                long remaining = Math.max(0L, TOAST_DURATION_MS - elapsed);
                float alpha =
                        remaining < TOAST_FADE_OUT_MS
                                ? Math.max(0.0f, remaining / (float) TOAST_FADE_OUT_MS)
                                : 1.0f;
                out.add(new ActiveToast(slot.toast(), slot.receivedAtMs(), easedSlide, alpha));
            }
            return List.copyOf(out);
        }
    }

    public int activeToastCount(long nowMs) {
        synchronized (toastQueue) {
            pruneExpiredLocked(nowMs);
            return toastQueue.size();
        }
    }

    public void clearToasts() {
        synchronized (toastQueue) {
            toastQueue.clear();
            seenToastIds.clear();
        }
    }

    /** Strict B-238 guard on the latest snapshot root ({@code equipmentContractVersion == 2}). */
    public boolean hasStrictEquipmentContract() {
        return snapshot.get().hasStrictEquipmentContract();
    }

    /** True when the given board row may be bought against the latest snapshot root. */
    public boolean isBoardPurchasable(BoardCatalogRow row) {
        return row != null
                && row.hasUsableEquipmentQuote(snapshot.get().equipmentContractVersion())
                && row.unlocked()
                && row.resolveRejectReason(snapshot.get().equipmentContractVersion()) == null;
    }

    /** Player-facing reject reason for a board row, or {@code null} when purchasable. */
    public EquipmentRejectReason boardRejectReason(BoardCatalogRow row) {
        if (row == null) {
            return EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED;
        }
        return row.resolveRejectReason(snapshot.get().equipmentContractVersion());
    }

    public void clear() {
        snapshot.set(MarketSnapshot.EMPTY);
        revision.set(0L);
        clearToasts();
    }

    private void pruneExpiredLocked(long nowMs) {
        Iterator<ToastSlot> it = toastQueue.iterator();
        while (it.hasNext()) {
            ToastSlot slot = it.next();
            if (nowMs - slot.receivedAtMs() >= TOAST_DURATION_MS) {
                it.remove();
            }
        }
    }
}
