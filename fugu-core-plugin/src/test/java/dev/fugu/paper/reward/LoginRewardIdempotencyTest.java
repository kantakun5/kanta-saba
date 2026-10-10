package dev.fugu.paper.reward;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.core.FuguCore;
import dev.fugu.paper.ticket.GachaTicketRarity;
import dev.fugu.rewards.RewardDefinition;
import dev.fugu.rewards.RewardGrantService;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LoginRewardIdempotencyTest {
    @TempDir Path temp;

    @Test
    void zeroCoinTicketGrantReplays() throws Exception {
        try (FuguCore core = FuguCore.open(temp.resolve("login.db"))) {
            ControlContext ctx = activate(core);
            RewardGrantService grants = new RewardGrantService(core.operations());
            RewardDefinition def =
                    new RewardDefinition(
                            "login_daily_common",
                            1,
                            "fugu_coin",
                            0L,
                            "item",
                            GachaTicketRarity.COMMON.entitlementPayloadJson(1));
            PlayerId player = new PlayerId("7f6ea1ec-386e-3cbd-a126-cc5c3d13273f");
            String day = LocalDate.now(ZoneId.of("Asia/Tokyo")).toString();
            IdempotencyKey key =
                    new IdempotencyKey("loginreward-" + player.value() + "-" + day + "-common");

            OperationService.OperationResult first = grants.grant(key, player, def, ctx);
            OperationService.OperationResult second = grants.grant(key, player, def, ctx);
            assertTrue(first.errorCode().isOk());
            assertTrue(second.errorCode().isOk());
            assertFalse(first.replay());
            assertTrue(second.replay());
        }
    }

    private static ControlContext activate(FuguCore core) {
        ControlPlaneService.AdoptResult adopted =
                core.controlPlane()
                        .adoptContract(
                                new ControlPlaneService.AdoptRequest(
                                        new DeploymentId("deploy-s3-paper-26.2-87"), 1L, true));
        assertTrue(adopted.errorCode().isOk());
        return adopted.adoptedContext();
    }
}
