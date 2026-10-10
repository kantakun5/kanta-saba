package dev.fugu.rewards;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.OperationStatus;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class RewardsBridgeTest {
    @Test
    void grantCompositeDelegatesToOperationService() {
        AtomicReference<OperationService.RewardOperationRequest> captured = new AtomicReference<>();
        OperationService fake =
                new OperationService() {
                    @Override
                    public OperationResult executeReward(RewardOperationRequest request) {
                        captured.set(request);
                        return OperationResult.ok(
                                new OperationId("op-1"), OperationStatus.COMMITTED, "ent-1", false);
                    }

                    @Override
                    public OperationResult getStatus(OperationId operationId) {
                        return OperationResult.error(FuguErrorCode.NOT_FOUND);
                    }
                };

        RewardsBridge bridge = new RewardsBridge(fake);
        ControlContext ctx = new ControlContext(new DeploymentId("dep"), 1L);
        OperationService.OperationResult result =
                bridge.grantComposite(
                        new RewardsBridge.CompositeGrantRequest(
                                new IdempotencyKey("login-day-1"),
                                new PlayerId("p1"),
                                Money.ofMinor(new CurrencyId("fugu_coin"), 100),
                                "login_bundle",
                                Map.of("item", "apple", "qty", 1L),
                                ctx));

        assertEquals(FuguErrorCode.OK, result.errorCode());
        assertEquals("login_bundle", captured.get().entitlementType());
        assertTrue(captured.get().entitlementPayloadJson().contains("apple"));
        assertEquals(100L, captured.get().sourceAmount().amountMinor());
    }
}
