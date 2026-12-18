package dev.fugu.companion.fabric.client.fishing;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Source-level contract for {@code FishingTerminalScreen} (B-255): the dex filter tooltips
 * carry the 67-species rarity breakdown (Common 20 / Uncommon 19 / Rare 14 / Epic 11 /
 * Legendary 3), and the milestone strip text lists every threshold including the new
 * 67-species chip. Screen classes are verified as text so no Minecraft bootstrap runs in
 * the test JVM.
 */
class FishingTerminalContractTest {

    private static String readClientSource(String relative) {
        Path moduleRelative = Path.of("src/client/java/" + relative);
        Path path =
                Files.exists(moduleRelative)
                        ? moduleRelative
                        : Path.of("fugu-companion-fabric/src/client/java/" + relative);
        assertTrue(Files.exists(path), "client source missing: " + path);
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("Failed to read " + path, e);
        }
    }

    @Test
    void filterTooltipsCarrySixtySevenSpeciesBreakdown() {
        String screen =
                readClientSource(
                        "dev/fugu/companion/fabric/client/fishing/FishingTerminalScreen.java");
        assertTrue(screen.contains("\"Common (20種)\""), "Common tooltip must count 20 species");
        assertTrue(
                screen.contains("\"Uncommon (19種)\""), "Uncommon tooltip must count 19 species");
        assertTrue(screen.contains("\"Rare (14種)\""), "Rare tooltip must count 14 species");
        assertTrue(screen.contains("\"Epic (11種)\""), "Epic tooltip must count 11 species");
        assertTrue(
                screen.contains("\"Legendary (3種)\""), "Legendary tooltip must count 3 species");
        assertTrue(screen.contains("\"全レア度 (67種)\""), "all-rarity tooltip must count 67 species");
        assertFalse(screen.contains("Common (18種)"), "stale 56-species Common count must be gone");
        assertFalse(
                screen.contains("Uncommon (15種)"), "stale 56-species Uncommon count must be gone");
        assertFalse(screen.contains("Rare (11種)"), "stale 56-species Rare count must be gone");
        assertFalse(screen.contains("Epic (9種)"), "stale 56-species Epic count must be gone");
        assertFalse(screen.contains("全レア度 (56種)"), "stale 56-species total must be gone");
    }

    @Test
    void milestoneStripListsAllThresholdsIncludingSixtySeven() {
        String screen =
                readClientSource(
                        "dev/fugu/companion/fabric/client/fishing/FishingTerminalScreen.java");
        assertTrue(
                screen.contains("10 / 20 / 30 / 35 / 45 / 56 / 67種で報酬解放"),
                "empty milestone strip must list the 67-species threshold last");
        assertFalse(
                screen.contains("45 / 56種で報酬解放"),
                "stale six-threshold milestone text must be gone");
    }

    @Test
    void milestoneChipsUseSevenChipGapAndCountOnlyFallback() {
        String screen =
                readClientSource(
                        "dev/fugu/companion/fabric/client/fishing/FishingTerminalScreen.java");
        // Seven chips share the strip at nominal width, so the chip gap is tightened to 2px
        // and long rewards (the new 100k chip) fall back to "<count>種" / the count alone
        // instead of truncating mid-number.
        assertTrue(screen.contains("int gap = 2;"), "seven-chip strip must use the 2px gap");
        assertTrue(
                screen.contains("m.count() + \"種\","),
                "unclaimed chips must fall back to a count-with-suffix label");
        assertTrue(
                screen.contains("String.valueOf(m.count())"),
                "unclaimed chips must fall back to the count alone as a last resort");
        assertTrue(
                screen.contains("int maxLabelW = Math.max(12, w - 4);"),
                "chip labels must use the widened 4px-inset allowance");
    }
}
