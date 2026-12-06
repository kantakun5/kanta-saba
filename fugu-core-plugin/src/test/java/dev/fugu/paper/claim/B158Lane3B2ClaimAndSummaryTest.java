package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.core.FuguCore;
import dev.fugu.paper.companion.EquipEnchantSummary;
import dev.fugu.rewards.MailboxClaimOrchestrator;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class B158Lane3B2ClaimAndSummaryTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final PlayerId PLAYER = new PlayerId("00000000-0000-0000-0000-0000000000b2");
    private static final DeploymentId DEPLOYMENT = new DeploymentId("dep-b158-claim");

    private record FakeItem(String key, int amount, int maxStack) {
        FakeItem withAmount(int next) {
            return new FakeItem(key, next, maxStack);
        }
    }

    @Test
    void resolveDeserializedCountRecoversLegacyCountOneAndHonorsExplicitCount() {
        assertEquals(16, EntitlementItemPayload.resolveDeserializedCount(16, true, 1));
        assertEquals(8, EntitlementItemPayload.resolveDeserializedCount(16, true, 8));
        assertEquals(16, EntitlementItemPayload.resolveDeserializedCount(16, false, 1));
        assertEquals(1, EntitlementItemPayload.resolveDeserializedCount(1, true, 1));
        assertEquals(5, EntitlementItemPayload.resolveDeserializedCount(1, true, 5));
        assertEquals(1, EntitlementItemPayload.resolveDeserializedCount(0, false, 1));
    }

    @Test
    void splitStackCountsRespectsMaxStackSizeWithoutOverstacking() {
        assertEquals(List.of(64, 6), EntitlementItemPayload.splitStackCounts(70, 64));
        assertEquals(List.of(1, 1, 1), EntitlementItemPayload.splitStackCounts(3, 1));
        assertEquals(List.of(64), EntitlementItemPayload.splitStackCounts(64, 64));
        assertEquals(List.of(), EntitlementItemPayload.splitStackCounts(0, 64));
    }

    @Test
    void canFitAllChecksCombinedCapacityForMultiStackClaims() {
        List<FakeItem> splitDiamonds =
                List.of(new FakeItem("diamond", 64, 64), new FakeItem("diamond", 6, 64));
        FakeItem[] oneSlotOnly = new FakeItem[] {null};
        assertFalse(canFitAllFake(oneSlotOnly, splitDiamonds));

        FakeItem[] partialAndEmpty = new FakeItem[] {new FakeItem("diamond", 58, 64), null};
        assertTrue(canFitAllFake(partialAndEmpty, splitDiamonds));

        List<FakeItem> threeSwords =
                List.of(
                        new FakeItem("diamond_sword", 1, 1),
                        new FakeItem("diamond_sword", 1, 1),
                        new FakeItem("diamond_sword", 1, 1));
        assertFalse(canFitAllFake(new FakeItem[] {null, null}, threeSwords));
        assertTrue(canFitAllFake(new FakeItem[] {null, null, null}, threeSwords));
    }

    @Test
    void summarizePayloadForChatStripsRawItemB64Blob() {
        String bigB64 = "H4sIAAAAAAAA".repeat(300);
        String json =
                "{\"id\":\"minecraft:diamond_sword\",\"count\":1,\"item_b64\":\""
                        + bigB64
                        + "\"}";
        String summary = MailboxClaimRunner.summarizePayloadForChat(json);
        assertFalse(summary.contains("H4sI"));
        assertTrue(summary.contains("minecraft:diamond_sword"));
        assertTrue(summary.contains("count=1"));
        assertTrue(summary.contains("[item_b64 omitted]"));

        String malformedWithB64 = "{\"bad\":true,\"item_b64\":\"" + bigB64 + "\"}";
        String malformedSummary = MailboxClaimRunner.summarizePayloadForChat(malformedWithB64);
        assertFalse(malformedSummary.contains("H4sI"));
        assertTrue(malformedSummary.contains("[omitted]"));

        String plainJson = "{\"id\":\"minecraft:diamond\",\"count\":2}";
        assertEquals(plainJson, MailboxClaimRunner.summarizePayloadForChat(plainJson));
    }

    @Test
    void claimBatchDoesNotDumpRawBase64AndDeliversMultiStackGifts() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlPlaneService.AdoptResult adopted =
                    core.controlPlane()
                            .adoptContract(new ControlPlaneService.AdoptRequest(DEPLOYMENT, 1L, true));
            assertEquals(FuguErrorCode.OK, adopted.errorCode());
            assertEquals(CoreLocalState.ACTIVE, adopted.localState());
            ControlContext ctx = adopted.adoptedContext();

            String bigB64 = "H4sIAAAAAAAA".repeat(250);
            String payload =
                    "{\"id\":\"minecraft:diamond\",\"count\":70,\"item_b64\":\""
                            + bigB64
                            + "\"}";
            OperationService.OperationResult reward =
                    core.operations()
                            .executeReward(
                                    new OperationService.RewardOperationRequest(
                                            new IdempotencyKey("b158-multistack-1"),
                                            PLAYER,
                                            Money.ofMinor(COIN, 100L),
                                            "item",
                                            payload,
                                            ctx));
            assertEquals(FuguErrorCode.OK, reward.errorCode());

            MailboxClaimOrchestrator mailbox =
                    new MailboxClaimOrchestrator(core.entitlements(), core.delivery());
            MailboxClaimRunner<FakeItem> runner =
                    new MailboxClaimRunner<>(
                            mailbox, core.delivery(), ctx, null, Logger.getLogger("test"));

            FakeItem[] storage = new FakeItem[] {null, null};
            List<String> messages = new ArrayList<>();
            int claimed =
                    runner.claimBatch(
                            PLAYER,
                            false,
                            messages::add,
                            new MailboxClaimRunner.ItemAdapter<>() {
                                @Override
                                public Optional<FakeItem> resolveGift(
                                        String payloadJson, Consumer<String> errorSink) {
                                    return Optional.empty();
                                }

                                @Override
                                public Optional<List<FakeItem>> resolveGifts(
                                        String payloadJson, Consumer<String> errorSink) {
                                    var parsed = EntitlementItemPayload.parse(payloadJson);
                                    if (parsed.isEmpty()) {
                                        return Optional.empty();
                                    }
                                    List<FakeItem> stacks = new ArrayList<>();
                                    for (int amt :
                                            EntitlementItemPayload.splitStackCounts(
                                                    parsed.get().count(), 64)) {
                                        stacks.add(new FakeItem("diamond", amt, 64));
                                    }
                                    return Optional.of(stacks);
                                }

                                @Override
                                public boolean canFit(FakeItem gift) {
                                    return false;
                                }

                                @Override
                                public boolean canFitAll(List<FakeItem> gifts) {
                                    return canFitAllFake(storage, gifts);
                                }

                                @Override
                                public FakeItem[] snapshotStorage() {
                                    return storage.clone();
                                }

                                @Override
                                public boolean addItem(FakeItem gift) {
                                    return false;
                                }

                                @Override
                                public boolean addItems(List<FakeItem> gifts) {
                                    int idx = 0;
                                    for (FakeItem gift : gifts) {
                                        if (idx >= storage.length) {
                                            return false;
                                        }
                                        storage[idx++] = gift;
                                    }
                                    return true;
                                }

                                @Override
                                public boolean observeSave() {
                                    return true;
                                }

                                @Override
                                public void restoreAndSave(FakeItem[] beforeStorage) {
                                    System.arraycopy(beforeStorage, 0, storage, 0, beforeStorage.length);
                                }
                            });

            assertEquals(1, claimed);
            assertEquals(64, storage[0].amount());
            assertEquals(6, storage[1].amount());
            assertTrue(messages.stream().noneMatch(m -> m.contains("H4sI")));
            assertTrue(messages.stream().anyMatch(m -> m.contains("[item_b64 omitted]")));
        }
    }

    @Test
    void equipEnchantSummaryPinsCursesBeforeUtf8Truncation() {
        List<String> bodyLines = new ArrayList<>();
        bodyLines.add("— 攻撃 —");
        for (int i = 1; i <= 35; i++) {
            bodyLines.add("エンチャント項目" + i + "  合計Lv2048  攻撃ダメージ+1200%  通常説明テキストを長くして2000バイト超えを再現します");
        }
        bodyLines.add("— 呪い —");
        bodyLines.add("束縛の呪い  Lv2048  束縛1024死");
        bodyLines.add("消滅の呪い  Lv2048  消滅Wipe100%");

        String rendered = EquipEnchantSummary.render(null, bodyLines);
        assertTrue(rendered.getBytes(StandardCharsets.UTF_8).length <= 2000);
        assertTrue(rendered.contains("— 呪い —"), rendered);
        assertTrue(rendered.contains("束縛の呪い  Lv2048  束縛1024死"), rendered);
        assertTrue(rendered.contains("消滅の呪い  Lv2048  消滅Wipe100%"), rendered);
        assertTrue(rendered.indexOf("— 呪い —") < rendered.indexOf("— 攻撃 —"));
        assertTrue(rendered.endsWith("…"));

        List<String> vanillaLines =
                List.of("防護  合計Lv120", "束縛の呪い  合計Lv1", "消滅の呪い  合計Lv2");
        List<String> prioritized = EquipEnchantSummary.prioritizeCurses(vanillaLines);
        assertEquals(
                List.of("束縛の呪い  合計Lv1", "消滅の呪い  合計Lv2", "防護  合計Lv120"),
                prioritized);
    }

    private static boolean canFitAllFake(FakeItem[] storage, List<FakeItem> gifts) {
        return ClaimStorageFit.canFitAll(
                storage,
                gifts,
                slot -> slot.amount() <= 0 || "air".equals(slot.key()),
                (a, b) -> a.key().equals(b.key()),
                FakeItem::amount,
                FakeItem::maxStack);
    }
}
