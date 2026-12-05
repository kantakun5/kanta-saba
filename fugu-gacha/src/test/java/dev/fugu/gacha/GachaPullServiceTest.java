package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.state.OperationStatus;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class GachaPullServiceTest {
    @Test
    void legacyTableStillRollsKnownRarity() {
        Set<String> ok = Set.of("Common", "Uncommon", "Rare", "Epic");
        GachaRewardTable table = new GachaRewardTable(new YamlConfiguration());
        for (int i = 0; i < 50; i++) {
            assertTrue(ok.contains(table.rollRarity()));
        }
    }

    @Test
    void usesSystemSinkAccountAndBuildsValidMailboxPayload() {
        assertEquals("system:sink", GachaPullService.SINK_ACCOUNT.value());

        byte[] sampleBytes = new byte[] {1, 2, 3, 4};
        String json = GachaPullService.buildItemMailPayload("fugu:gacha_ticket_common", 5, sampleBytes);
        String b64 = Base64.getEncoder().encodeToString(sampleBytes);
        assertTrue(json.contains("\"id\":\"fugu:gacha_ticket_common\""));
        assertTrue(json.contains("\"count\":5"));
        assertTrue(json.contains("\"item_b64\":\"" + b64 + "\""));

        String sanitized = GachaPullService.buildItemMailPayload("bad\"id\\", 0, "abc".getBytes(StandardCharsets.UTF_8));
        assertTrue(sanitized.contains("\"id\":\"badid\""));
        assertTrue(sanitized.contains("\"count\":1"));
    }

    @Test
    void sinkChargeResultRequiresNoErrorAndOkCode() {
        CurrencyService.PostingResult ok = CurrencyService.PostingResult.committed(new OperationId("op-1"), false);
        assertTrue(GachaPullService.isSinkChargeOk(ok, null));
        assertFalse(GachaPullService.isSinkChargeOk(ok, new RuntimeException("timeout")));
        assertFalse(GachaPullService.isSinkChargeOk(null, null));
        assertFalse(
                GachaPullService.isSinkChargeOk(
                        CurrencyService.PostingResult.error(FuguErrorCode.VALIDATION_FAILED), null));
    }

    @Test
    void shouldRunUiOnMainNeverRunsAsyncTaskWhenPluginDisabled() {
        assertTrue(GachaPullService.shouldRunUiOnMain(true, true));
        assertTrue(GachaPullService.shouldRunUiOnMain(true, false));
        assertTrue(GachaPullService.shouldRunUiOnMain(false, true));
        assertFalse(GachaPullService.shouldRunUiOnMain(false, false));
    }

    @Test
    void tryEnqueuePreparedMailUsesCapturedOperationServiceWithoutBukkit() {
        AtomicReference<OperationService.RewardOperationRequest> captured = new AtomicReference<>();
        OperationService okService =
                new OperationService() {
                    @Override
                    public OperationResult executeReward(RewardOperationRequest request) {
                        captured.set(request);
                        return OperationResult.ok(
                                new OperationId("mail-1"), OperationStatus.COMMITTED, "item-1", false);
                    }

                    @Override
                    public OperationResult getStatus(OperationId operationId) {
                        return OperationResult.error(FuguErrorCode.NOT_FOUND);
                    }
                };
        ControlContext ctx = new ControlContext(new DeploymentId("test-deploy"), 1L);
        CurrencyId cid = new CurrencyId("fugu_coin");
        UUID playerId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        Logger logger = Logger.getLogger("gacha-pull-test");

        assertTrue(
                GachaPullService.tryEnqueuePreparedMail(
                        okService, ctx, cid, playerId, "{\"id\":\"fugu:gacha_ticket_common\"}", "idem-1", logger));
        assertEquals("item", captured.get().entitlementType());
        assertEquals("idem-1", captured.get().idempotencyKey().value());

        OperationService throwingService =
                new OperationService() {
                    @Override
                    public OperationResult executeReward(RewardOperationRequest request) {
                        throw new IllegalStateException("core down");
                    }

                    @Override
                    public OperationResult getStatus(OperationId operationId) {
                        return OperationResult.error(FuguErrorCode.INTERNAL);
                    }
                };
        assertFalse(
                GachaPullService.tryEnqueuePreparedMail(
                        throwingService, ctx, cid, playerId, "{}", "idem-2", logger));
        assertFalse(
                GachaPullService.tryEnqueuePreparedMail(
                        null, ctx, cid, playerId, "{}", "idem-3", logger));
    }
}
