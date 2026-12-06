package dev.fugu.companion.client.auction;

import dev.fugu.companion.client.auction.AuctionSnapshot.ListingView;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe singleton client-side state holder for the Auction House snapshot, currently
 * selected listing, and 2-click buyout confirmation arming window.
 */
public final class AuctionClientState {
    public static final long BUYOUT_CONFIRM_THRESHOLD_MINOR = 500_000L;
    public static final long BUYOUT_ARM_WINDOW_MS = 8_000L;

    private static final AuctionClientState INSTANCE = new AuctionClientState();

    private record BuyoutArm(String listingId, long armedAtMs) {}

    private final AtomicReference<AuctionSnapshot> current =
            new AtomicReference<>(AuctionSnapshot.EMPTY);
    private final AtomicReference<String> selectedListingId = new AtomicReference<>("");
    private final AtomicReference<BuyoutArm> buyoutArm = new AtomicReference<>(null);

    private AuctionClientState() {}

    public static AuctionClientState get() {
        return INSTANCE;
    }

    public AuctionSnapshot snapshot() {
        return current.get();
    }

    public AuctionSnapshot onSnapshotBytes(byte[] bytes) {
        AuctionSnapshot decoded = AuctionProtocolCodec.decodeSnapshotS2C(bytes);
        applySnapshot(decoded);
        return decoded;
    }

    public void setSnapshotForTest(AuctionSnapshot snap) {
        applySnapshot(snap == null ? AuctionSnapshot.EMPTY : snap);
    }

    public void reset() {
        current.set(AuctionSnapshot.EMPTY);
        selectedListingId.set("");
        buyoutArm.set(null);
    }

    public String selectedListingId() {
        return selectedListingId.get();
    }

    public void selectListing(String listingId) {
        String normalized = listingId == null ? "" : listingId.trim();
        String prev = selectedListingId.getAndSet(normalized);
        if (!normalized.equals(prev)) {
            BuyoutArm arm = buyoutArm.get();
            if (arm != null && !arm.listingId().equals(normalized)) {
                buyoutArm.compareAndSet(arm, null);
            }
        }
    }

    public boolean isBuyoutArmed(String listingId, long nowMs) {
        if (listingId == null || listingId.isBlank()) {
            return false;
        }
        BuyoutArm arm = buyoutArm.get();
        if (arm == null) {
            return false;
        }
        if (!arm.listingId().equals(listingId.trim())) {
            return false;
        }
        long elapsed = nowMs - arm.armedAtMs();
        if (elapsed < 0L || elapsed >= BUYOUT_ARM_WINDOW_MS) {
            buyoutArm.compareAndSet(arm, null);
            return false;
        }
        return true;
    }

    public void armBuyout(String listingId, long nowMs) {
        if (listingId == null || listingId.isBlank()) {
            buyoutArm.set(null);
            return;
        }
        String normalized = listingId.trim();
        selectedListingId.set(normalized);
        buyoutArm.set(new BuyoutArm(normalized, nowMs));
    }

    public void clearBuyoutArm() {
        buyoutArm.set(null);
    }

    public static boolean needsBuyoutConfirm(ListingView listing) {
        return listing != null
                && (listing.buyoutMinor() >= BUYOUT_CONFIRM_THRESHOLD_MINOR || listing.cursed());
    }

    private void applySnapshot(AuctionSnapshot decoded) {
        AuctionSnapshot prev = current.getAndSet(decoded);
        if (!decoded.open()) {
            selectedListingId.set("");
            buyoutArm.set(null);
            return;
        }
        boolean viewChanged =
                prev == null
                        || !prev.open()
                        || !prev.tab().equals(decoded.tab())
                        || !prev.category().equals(decoded.category())
                        || !prev.sort().equals(decoded.sort())
                        || !prev.query().equals(decoded.query())
                        || prev.page() != decoded.page();
        String sel = selectedListingId.get();
        boolean vanished = !sel.isEmpty() && decoded.findListing(sel) == null;
        if (vanished) {
            selectedListingId.compareAndSet(sel, "");
            sel = "";
        }
        if (viewChanged && sel.isEmpty()
                && !AuctionSnapshot.TAB_HISTORY.equals(decoded.tab())
                && !decoded.listings().isEmpty()) {
            selectedListingId.set(decoded.listings().get(0).id());
        }
        BuyoutArm arm = buyoutArm.get();
        if (arm != null && (viewChanged || decoded.findListing(arm.listingId()) == null)) {
            buyoutArm.compareAndSet(arm, null);
        }
    }
}
