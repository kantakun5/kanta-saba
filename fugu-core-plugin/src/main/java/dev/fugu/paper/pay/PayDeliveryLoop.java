package dev.fugu.paper.pay;

/**
 * Batch rule for login notification delivery. A full batch means there may be more rows, so the
 * runtime schedules the next batch for the next tick instead of leaving the rest for the next login.
 */
final class PayDeliveryLoop {
    static final int BATCH_SIZE = 50;

    private PayDeliveryLoop() {}

    static boolean more(int claimed, int requested) {
        return claimed >= requested;
    }
}
