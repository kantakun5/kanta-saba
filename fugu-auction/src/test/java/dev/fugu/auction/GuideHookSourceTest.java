package dev.fugu.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** B-287 guide hook must stay after a persisted listing only (source-structure guard). */
class GuideHookSourceTest {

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

    private static void assertHookWrapped(String src, int hook) {
        assertTrue(hook >= 0, "CH5_AUCTION hook must exist");
        String before = src.substring(Math.max(0, hook - 80), hook);
        assertTrue(before.contains("try {"), "CH5_AUCTION hook must be inside try");
        String after = src.substring(hook, Math.min(src.length(), hook + 200));
        assertTrue(
                after.contains("catch (Throwable ignored)"),
                "CH5_AUCTION hook must be guarded by catch (Throwable)");
    }

    @Test
    void auctionHookFollowsSuccessfulListingInsert() throws Exception {
        String src =
                Files.readString(
                        Path.of("src/main/java/dev/fugu/auction/AuctionHouseService.java"));
        int insert = src.indexOf("store.insertListing(listing);");
        int hook = src.indexOf("AdventureGuideSteps.CH5_AUCTION");
        assertTrue(insert >= 0 && hook > insert, "CH5_AUCTION must follow insertListing success");
        assertEquals(1, count(src, "AdventureGuideSteps.CH5_AUCTION"));
        assertHookWrapped(src, hook);
    }

    @Test
    void liveAuctionHookFollowsSuccessfulSell() throws Exception {
        String src =
                Files.readString(Path.of("src/main/java/dev/fugu/auction/AuctionService.java"));
        int announced =
                src.indexOf("broadcast(AuctionTexts.announced(created.sellerName");
        int hook = src.indexOf("AdventureGuideSteps.CH5_AUCTION");
        assertTrue(
                announced >= 0 && hook > announced,
                "CH5_AUCTION must follow successful live sell announcement");
        assertEquals(1, count(src, "AdventureGuideSteps.CH5_AUCTION"));
        assertHookWrapped(src, hook);
    }
}
