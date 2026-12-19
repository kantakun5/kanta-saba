package dev.fugu.paper.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * B-287: {@code AchievementGui.open} のガイドフックはインベントリ表示成功後にのみ
 * 呼ばれ、{@code try/catch Throwable} で囲まれていることをソース契約で固定する
 * （他モジュールの AdventureGuideHookSourceContractTest と同流儀）。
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
    void achievementsHookStaysAfterInventoryOpen() throws Exception {
        String code =
                Files.readString(
                        Path.of("src/main/java/dev/fugu/paper/menu/AchievementGui.java"),
                        StandardCharsets.UTF_8);
        int openMethod = code.indexOf("public void open(Player player)");
        int inventoryOpen = code.indexOf("player.openInventory(inv);", Math.max(openMethod, 0));
        int hook = code.indexOf("AdventureGuideSteps.CH2_ACHIEVEMENTS");
        assertTrue(openMethod >= 0, "AchievementGui.open must exist");
        assertTrue(inventoryOpen > openMethod, "openInventory call must exist inside open()");
        assertTrue(hook > inventoryOpen, "markStep must only run after successful inventory open");
        assertEquals(1, count(code, "AdventureGuideSteps.CH2_ACHIEVEMENTS"));
        int tryStart = code.lastIndexOf("try {", hook);
        assertTrue(tryStart > inventoryOpen, "hook must be wrapped in try (after inventory open)");
        String afterHook = code.substring(hook, Math.min(code.length(), hook + 200));
        assertTrue(
                afterHook.contains("catch (Throwable"),
                "hook must be guarded by catch (Throwable)");
    }
}
