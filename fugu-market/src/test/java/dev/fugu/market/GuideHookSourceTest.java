package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** B-287 guide hook must stay on settled buy/sell only (source-structure guard). */
class GuideHookSourceTest {

    private static String brokerSource() throws Exception {
        return Files.readString(Path.of("src/main/java/dev/fugu/market/MarketBroker.java"));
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

    @Test
    void buyHookFollowsSettledBuyApplication() throws Exception {
        String src = brokerSource();
        int settled = src.indexOf("recordSettledTrade(order);");
        int buyCall = src.indexOf("markGuideMarketStep(order.player);");
        int bought = src.indexOf("MarketTexts.bought(");
        assertTrue(
                settled >= 0 && buyCall > settled && bought > buyCall,
                "CH5_MARKET buy call must follow recordSettledTrade on the bought path");
    }

    @Test
    void sellHookIsInsideTellSoldAndSingleStepConstant() throws Exception {
        String src = brokerSource();
        int tellSold = src.indexOf("private void tellSold(");
        assertTrue(tellSold >= 0);
        int nextMethod = src.indexOf("public long profitCapMinor(", tellSold);
        String sellRegion = src.substring(tellSold, nextMethod < 0 ? src.length() : nextMethod);
        assertTrue(sellRegion.contains("markGuideMarketStep(order.player);"));
        assertEquals(2, count(src, "markGuideMarketStep(order.player);"));
        assertEquals(2, count(src, "AdventureGuideSteps.CH5_MARKET"));
        assertTrue(
                src.contains("AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH5_MARKET)"),
                "online player must use the Player overload");
        assertTrue(
                src.contains("AdventureGuideSignals.markStep(playerId, AdventureGuideSteps.CH5_MARKET)"),
                "offline player must fall back to the UUID overload");
    }
}
