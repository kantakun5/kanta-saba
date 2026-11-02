package dev.fugu.contracts.trade;

/**
 * Enforces the shop settlement order: reserve items, capture money, then deliver items.
 *
 * <p>This guard is intentionally tiny and side-effect free. A service calls {@link #reserved()}
 * after taking the item out of its source, {@link #captured()} only after the currency capture
 * succeeds, and {@link #delivered()} after the item reaches the destination. A failed capture calls
 * {@link #compensated()} before returning the reserved item.
 */
public final class SettlementGuard {
    public enum Stage {
        NEW,
        RESERVED,
        CAPTURED,
        DELIVERED,
        COMPENSATED
    }

    private Stage stage = Stage.NEW;

    public synchronized void reserved() {
        require(Stage.NEW, "reserve");
        stage = Stage.RESERVED;
    }

    public synchronized void captured() {
        require(Stage.RESERVED, "capture");
        stage = Stage.CAPTURED;
    }

    public synchronized void delivered() {
        require(Stage.CAPTURED, "deliver");
        stage = Stage.DELIVERED;
    }

    public synchronized void compensated() {
        if (stage == Stage.DELIVERED) {
            throw new IllegalStateException("cannot compensate after delivery");
        }
        stage = Stage.COMPENSATED;
    }

    public synchronized boolean canDeliver() {
        return stage == Stage.CAPTURED;
    }

    public synchronized Stage stage() {
        return stage;
    }

    private void require(Stage expected, String action) {
        if (stage != expected) {
            throw new IllegalStateException(
                    "cannot " + action + " at stage " + stage + " (expected " + expected + ")");
        }
    }
}
