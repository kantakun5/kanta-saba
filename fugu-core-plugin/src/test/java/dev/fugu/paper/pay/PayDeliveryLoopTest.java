package dev.fugu.paper.pay;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** P2-4: a full login-delivery batch means there may be more, so the runtime continues. */
class PayDeliveryLoopTest {
    @Test
    void aFullBatchContinuesUntilEmpty() {
        assertTrue(PayDeliveryLoop.more(50, PayDeliveryLoop.BATCH_SIZE));
        assertFalse(PayDeliveryLoop.more(49, PayDeliveryLoop.BATCH_SIZE));
        assertFalse(PayDeliveryLoop.more(1, PayDeliveryLoop.BATCH_SIZE));
        assertFalse(PayDeliveryLoop.more(0, PayDeliveryLoop.BATCH_SIZE));
    }

    @Test
    void batchSizeIsFifty() {
        assertTrue(PayDeliveryLoop.BATCH_SIZE == 50);
    }
}
