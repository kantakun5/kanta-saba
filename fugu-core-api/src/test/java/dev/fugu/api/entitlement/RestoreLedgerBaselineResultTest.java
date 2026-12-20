package dev.fugu.api.entitlement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import org.junit.jupiter.api.Test;

class RestoreLedgerBaselineResultTest {

    @Test
    void okFactoryCarriesBaselineFields() {
        var result = RestoreLedgerBaselineResult.ok(7L, 42L, "cp-1");
        assertTrue(result.ok());
        assertEquals(FuguErrorCode.OK, result.errorCode());
        assertEquals(7L, result.restoreLedgerGeneration());
        assertEquals(42L, result.minCoreOperationsCount());
        assertEquals("cp-1", result.restoreCheckpointId());
        assertNull(result.detail());
    }

    @Test
    void errorFactoryIsFailClosedAndNormalizesOkCode() {
        var result = RestoreLedgerBaselineResult.error(FuguErrorCode.OK);
        assertFalse(result.ok());
        assertEquals(FuguErrorCode.INTERNAL, result.errorCode());
        assertEquals(0L, result.restoreLedgerGeneration());
        assertEquals(0L, result.minCoreOperationsCount());
        assertNull(result.restoreCheckpointId());
    }

    @Test
    void compactConstructorNormalizesCodeConsistency() {
        var ok = new RestoreLedgerBaselineResult(FuguErrorCode.INTERNAL, true, 1L, 0L, "cp", null);
        assertEquals(FuguErrorCode.OK, ok.errorCode());
        var failed = new RestoreLedgerBaselineResult(FuguErrorCode.OK, false, 0L, 0L, null, null);
        assertEquals(FuguErrorCode.INTERNAL, failed.errorCode());
    }

    @Test
    void defaultServiceImplementationFailsClosed() {
        EntitlementService service = request -> EntitlementService.MailboxResult.error(FuguErrorCode.INTERNAL);
        var context = new ControlContext(new DeploymentId("dep-test"), 1L);
        var result = service.restoreLedgerBaseline(new RestoreLedgerBaselineRequest(context));
        assertFalse(result.ok());
        assertEquals(FuguErrorCode.INTERNAL, result.errorCode());
    }
}
