package dev.fugu.cooking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * B-287: 調理ガイドフックは調理完了コールバック（全4種の完了ハンドラ後）でのみ呼ばれる
 * （Bukkit 未起動の単体テストでは実経路を実行できないためソース契約で固定する）。
 */
class AdventureGuideHookSourceContractTest {

    private static int count(String code, String needle) {
        int n = 0;
        int i = 0;
        while ((i = code.indexOf(needle, i)) >= 0) {
            n++;
            i += needle.length();
        }
        return n;
    }

    @Test
    void cookHookFiresOnceAfterCompletionDispatch() throws Exception {
        String code =
                Files.readString(
                        Path.of("src/main/java/dev/fugu/cooking/FuguCookingPlugin.java"),
                        StandardCharsets.UTF_8);
        int dispatch = code.indexOf("case CAULDRON_SUB_RECIPE -> handleCauldronSubRecipeComplete");
        int hook = code.indexOf("AdventureGuideSteps.CH3_COOK");
        assertTrue(dispatch >= 0 && hook > dispatch, "全完了ハンドラの後にのみ markStep する");
        assertEquals(1, count(code, "AdventureGuideSteps.CH3_COOK"));
        assertTrue(
                code.contains("AdventureGuideSignals.markStep(playerUuid, AdventureGuideSteps.CH3_COOK)"),
                "CH3_COOK は通知先 player ではなく料理人帰属 playerUuid で記録する");
        assertTrue(
                !code.contains("AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH3_COOK)"),
                "CH3_COOK は回収者フォールバック先の通知対象で記録してはならない");
    }
}
