package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** B-287 guide hooks must stay on confirmed shop trades only (source-structure guard). */
class GuideHookSourceTest {

    private static String purchaseSource() throws Exception {
        return Files.readString(
                Path.of("src/main/java/dev/fugu/villager/VillagerPurchaseService.java"));
    }

    private static String sellSource() throws Exception {
        return Files.readString(Path.of("src/main/java/dev/fugu/villager/TraderSellService.java"));
    }

    private static int count(String haystack, String needle) {
        int found = 0;
        int from = 0;
        while (true) {
            int at = haystack.indexOf(needle, from);
            if (at < 0) {
                return found;
            }
            found++;
            from = at + needle.length();
        }
    }

    private static String region(String src, String startMarker) {
        int start = src.indexOf(startMarker);
        assertTrue(start >= 0, "missing method region " + startMarker);
        int next = src.indexOf("\n    private ", start + startMarker.length());
        return next < 0 ? src.substring(start) : src.substring(start, next);
    }

    @Test
    void everyPurchaseSuccessPathMarksShopStep() throws Exception {
        String src = purchaseSource();
        for (String method :
                new String[] {
                    "private void afterFixedBuy(",
                    "private void afterFuguPotionBuy(",
                    "private void afterFuguCookingBuy(",
                    "private void afterVanillaEmeraldBuy(",
                    "private void afterBarter(",
                    "private void settleItemOnly(",
                    "public void tryCompanionBuy(",
                    "private boolean buyEquipmentClassic(",
                    "private boolean buyEquipmentCompanion(",
                }) {
            assertTrue(
                    region(src, method).contains("AdventureGuideSteps.CH5_SHOP"),
                    method + " must mark CH5_SHOP on success");
        }
        assertEquals(9, count(src, "AdventureGuideSteps.CH5_SHOP"));
        String companionBuy = region(src, "public void tryCompanionBuy(");
        int companionSeq = companionBuy.indexOf("runDeliveredCompletionSequence(");
        int companionHook = companionBuy.indexOf("AdventureGuideSteps.CH5_SHOP");
        int companionFinish =
                companionBuy.indexOf("finishBuy(notifyOnDone, true, okMsg, itemName, totalPrice);");
        assertTrue(
                companionSeq >= 0
                        && companionHook > companionSeq
                        && companionFinish > companionHook,
                "Companion buy CH5_SHOP must follow the completion sequence and precede finishBuy");
        String equipmentClassic = region(src, "private boolean buyEquipmentClassic(");
        int classicOk = equipmentClassic.indexOf("result.ok()");
        int classicHook = equipmentClassic.indexOf("AdventureGuideSteps.CH5_SHOP");
        int classicOnlineGuard = equipmentClassic.indexOf("if (player.isOnline()) {");
        int classicOnlineReturn = equipmentClassic.indexOf("if (!player.isOnline())");
        assertTrue(
                classicOk >= 0 && classicHook > classicOk,
                "Equipment classic CH5_SHOP must follow result.ok()");
        assertTrue(
                classicOnlineGuard > classicOk && classicHook > classicOnlineGuard,
                "Equipment classic CH5_SHOP must follow the online-only block, not sit inside it");
        assertTrue(
                classicOnlineReturn < 0 || classicHook < classicOnlineReturn,
                "Equipment classic CH5_SHOP must not be skipped by an online early return before the hook");
        assertTrue(
                equipmentClassic.contains("playerUuid, AdventureGuideSteps.CH5_SHOP"),
                "Equipment classic CH5_SHOP must use the UUID-based markStep so offline completion is recorded");
        assertEquals(
                1,
                count(equipmentClassic, "AdventureGuideSteps.CH5_SHOP"),
                "Equipment classic must mark CH5_SHOP exactly once");
        String equipmentCompanion = region(src, "private boolean buyEquipmentCompanion(");
        int equipmentOk = equipmentCompanion.indexOf("result.ok()");
        int equipmentHook = equipmentCompanion.indexOf("AdventureGuideSteps.CH5_SHOP");
        int equipmentFinish = equipmentCompanion.indexOf("finishBuy(", equipmentHook);
        assertTrue(
                equipmentOk >= 0 && equipmentHook > equipmentOk && equipmentFinish > equipmentHook,
                "Equipment companion CH5_SHOP must follow result.ok() and precede finishBuy");
    }

    @Test
    void sellSuccessPathMarksShopStepAfterPaymentConfirmed() throws Exception {
        String src = sellSource();
        String afterPay =
                region(src, "private void afterPay(");
        int paidCheck = afterPay.indexOf("result.errorCode() == FuguErrorCode.OK");
        int hook = afterPay.indexOf("AdventureGuideSteps.CH5_SHOP");
        assertTrue(paidCheck >= 0 && hook > paidCheck, "CH5_SHOP must follow paid confirmation");
        assertEquals(2, count(src, "AdventureGuideSteps.CH5_SHOP"));
    }

    @Test
    void sellCommittedVerifiedRecoveryPathMarksShopStep() throws Exception {
        String src = sellSource();
        int committed = src.indexOf("case COMMITTED_VERIFIED -> {");
        int committedMsg = src.indexOf("\"売却完了（確定を確認しました）\"");
        int hook = src.indexOf("AdventureGuideSteps.CH5_SHOP", committedMsg);
        assertTrue(
                committed >= 0 && committedMsg > committed && hook > committedMsg,
                "Committed-verified recovery CH5_SHOP must follow the verified completion message");
        int finish = src.indexOf("finishSell(", hook);
        assertTrue(finish > hook, "Committed-verified recovery CH5_SHOP must precede finishSell");
    }
}
