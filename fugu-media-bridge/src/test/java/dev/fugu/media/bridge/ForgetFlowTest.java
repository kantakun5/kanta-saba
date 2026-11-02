package dev.fugu.media.bridge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ForgetFlowTest {
    @Test
    void localRemovalOnlyAfterSuccessOrAlreadyGone() {
        assertTrue(ForgetFlow.removeLocal(true, "OK"));
        assertTrue(ForgetFlow.removeLocal(false, "ASSET_DELETED"));
        assertTrue(ForgetFlow.removeLocal(false, "ASSET_EXPIRED"));
        assertTrue(ForgetFlow.removeLocal(false, "UNKNOWN_ASSET"));
        assertFalse(ForgetFlow.removeLocal(false, "IO"));
        assertFalse(ForgetFlow.removeLocal(false, "INTERNAL"));
        assertFalse(ForgetFlow.removeLocal(false, null));
    }
}
