package dev.fugu.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * B-287: 釣りガイドフックは釣果配布（deliverCaughtFish）でのみ呼ばれる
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
    void fishHookFiresOnceAfterCatchDelivery() throws Exception {
        String code =
                Files.readString(
                        Path.of("src/main/java/dev/fugu/fishing/FishingGameplayService.java"),
                        StandardCharsets.UTF_8);
        int delivered = code.indexOf("FishingRodHelper.giveOrDrop(player, FishItems.createFishItem(stored));");
        int hook = code.indexOf("AdventureGuideSteps.CH3_FISH");
        assertTrue(delivered >= 0 && hook > delivered, "釣果配布後にのみ markStep する");
        assertEquals(1, count(code, "AdventureGuideSteps.CH3_FISH"));
    }
}
