package dev.fugu.paper.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * B-287: ログイン報酬／デイリーのガイドフックは権限ゲートの後・GUI表示成功後にのみ
 * 呼ばれ、{@code try/catch Throwable} で囲まれていることをソース契約で固定する
 * （Bukkit 未起動の単体テストでは実経路を実行できないため、他モジュールの
 * AdventureGuideHookSourceContractTest と同流儀）。
 */
class AdventureGuideHookSourceContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of(relative), StandardCharsets.UTF_8);
    }

    private static int count(String code, String needle) {
        int n = 0;
        int i = 0;
        while ((i = code.indexOf(needle, i)) >= 0) {
            n++;
            i += needle.length();
        }
        return n;
    }

    private static void assertHookContract(String code, String stepConstant, String label) {
        int permissionGate = code.indexOf("hasPermission(\"fugu.rewards.use\")");
        int guiOpen = code.indexOf("gui.open(player);");
        int hook = code.indexOf(stepConstant);
        assertTrue(permissionGate >= 0, label + ": permission gate must exist");
        assertTrue(guiOpen > permissionGate, label + ": GUI open must follow the permission gate");
        assertTrue(hook > guiOpen, label + ": markStep must only run after successful GUI open");
        assertEquals(1, count(code, stepConstant), label + ": exactly one hook call site");
        int tryStart = code.lastIndexOf("try {", hook);
        assertTrue(tryStart > guiOpen, label + ": hook must be wrapped in try (after GUI open)");
        String afterHook = code.substring(hook, Math.min(code.length(), hook + 200));
        assertTrue(
                afterHook.contains("catch (Throwable"),
                label + ": hook must be guarded by catch (Throwable)");
    }

    @Test
    void loginRewardHookStaysAfterPermissionGateAndGuiOpen() throws Exception {
        String code = read("src/main/java/dev/fugu/paper/reward/LoginRewardCommand.java");
        assertHookContract(code, "AdventureGuideSteps.CH2_LOGIN", "LoginRewardCommand CH2_LOGIN");
    }

    @Test
    void dailyChallengeHookStaysAfterPermissionGateAndGuiOpen() throws Exception {
        String code = read("src/main/java/dev/fugu/paper/reward/DailyChallengeCommand.java");
        assertHookContract(code, "AdventureGuideSteps.CH2_DAILY", "DailyChallengeCommand CH2_DAILY");
    }
}
